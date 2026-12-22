package vn.edu.p2p.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import vn.edu.p2p.protocol.ChatPayloads;
import vn.edu.p2p.protocol.FrameCodec;

@Timeout(12)
class SessionDispatcherTest {
    @Test
    void concurrentFileOffersAreRejectedWithoutClosingTheReusableConnection() throws Exception {
        try (var leftIn = new PipedInputStream(8192);
                var rightIn = new PipedInputStream(8192);
                var leftOut = new PipedOutputStream(rightIn);
                var rightOut = new PipedOutputStream(leftIn)) {
            var left = new SessionDispatcher(leftIn, leftOut, () -> {}, 10000, true);
            var right = new SessionDispatcher(rightIn, rightOut, () -> {}, 10000, true);
            left.start();
            right.start();
            try {
                var a = UUID.randomUUID();
                var b = UUID.randomUUID();
                String hash = "0".repeat(64);
                left.startOutgoingFile(a);
                right.startOutgoingFile(b);
                left.write(vn.edu.p2p.protocol.FilePayloads.offer(
                        new vn.edu.p2p.protocol.FilePayloads.Offer(a, "a.txt", 0, hash)));
                right.write(vn.edu.p2p.protocol.FilePayloads.offer(
                        new vn.edu.p2p.protocol.FilePayloads.Offer(b, "b.txt", 0, hash)));
                var leftResponse = left.readFile(false);
                var rightResponse = right.readFile(false);
                assertEquals(vn.edu.p2p.protocol.MessageType.REJECT, leftResponse.type());
                assertEquals(vn.edu.p2p.protocol.MessageType.REJECT, rightResponse.type());
                assertEquals(a, vn.edu.p2p.protocol.FilePayloads.controlId(leftResponse));
                assertEquals(b, vn.edu.p2p.protocol.FilePayloads.controlId(rightResponse));
                left.releaseFile(a);
                right.releaseFile(b);
                assertTrue(left.canStartFile());
                assertTrue(right.canStartFile());
                assertTrue(left.snapshot().available());
                assertTrue(right.snapshot().available());
            } finally {
                left.stop(new IOException("Test completed"));
                right.stop(new IOException("Test completed"));
            }
        }
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean() && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertTrue(condition.getAsBoolean());
    }

    @Test
    void backpressureAndShutdownFailQueuedMessagesWithoutDisclosure() throws Exception {
        var d = new SessionDispatcher(new ByteArrayInputStream(new byte[0]), new ByteArrayOutputStream(), () -> {}, 10000);
        for (int i = 0; i < 32; ++i) {
            d.enqueue("private-marker");
        }
        assertThrows(IOException.class, () -> d.enqueue("overflow"));
        var first = d.snapshot();
        assertFalse(first.toString().contains("private-marker"));
        assertTrue(first.entries().stream().allMatch(e -> e.status() == ChatSnapshot.Status.PENDING));
        assertTrue(d.stop(new IOException()));
        assertFalse(d.stop(new IOException()));
        assertThrows(IOException.class, () -> d.enqueue("disconnected"));
        assertTrue(d.snapshot().entries().stream().allMatch(e -> e.status() == ChatSnapshot.Status.FAILED));
        assertEquals(ChatSnapshot.Status.PENDING, first.entries().getFirst().status());
    }

    @Test
    void ackDeadlineUnknownDuplicateAndLateAck() throws Exception {
        try (var input = new PipedInputStream(8192); var peer = new PipedOutputStream(input)) {
            var d = new SessionDispatcher(input, new ByteArrayOutputStream(), () -> {}, 10000);
            d.start();
            var first = d.enqueue("a");
            var second = d.enqueue("b");
            await(() -> d.snapshot().entries().stream().allMatch(e -> e.status() == ChatSnapshot.Status.SENT));
            FrameCodec.write(ChatPayloads.ack(UUID.randomUUID()), peer);
            FrameCodec.write(ChatPayloads.ack(second), peer);
            FrameCodec.write(ChatPayloads.ack(second), peer);
            peer.flush();
            await(() -> d.snapshot().entries().getLast().status() == ChatSnapshot.Status.DELIVERED);
            assertEquals(ChatSnapshot.Status.SENT, d.snapshot().entries().getFirst().status());
            d.expire(System.nanoTime() + TimeUnit.SECONDS.toNanos(16));
            FrameCodec.write(ChatPayloads.ack(first), peer);
            FrameCodec.write(ChatPayloads.message(UUID.randomUUID(), "barrier"), peer);
            peer.flush();
            await(() -> d.snapshot().received() == 1);
            assertEquals(ChatSnapshot.Status.FAILED, d.snapshot().entries().getFirst().status());
        }
    }

    @Test
    void partialFrameCannotKeepDuplexConnectionOpen() throws Exception {
        try (var input = new PipedInputStream(); var peer = new PipedOutputStream(input)) {
            var aborted = new CountDownLatch(1);
            var d = new SessionDispatcher(input, new ByteArrayOutputStream(), aborted::countDown, 250);
            d.start();
            peer.write(0);
            peer.flush();
            assertTrue(aborted.await(3, TimeUnit.SECONDS));
            assertFalse(d.snapshot().available());
        }
    }

    @Test
    void duplicateAfterEvictionClosesOnlyOwningSession() throws Exception {
        try (var input = new PipedInputStream(8192); var peer = new PipedOutputStream(input)) {
            var closed = new CountDownLatch(1);
            var output = new ByteArrayOutputStream();
            var d = new SessionDispatcher(input, output, closed::countDown, 10000);
            d.start();
            var first = UUID.randomUUID();
            for (int n = 0; n < 501; n++) {
                FrameCodec.write(ChatPayloads.message(n == 0 ? first : UUID.randomUUID(), "test"), peer);
                if ((n + 1) % 25 == 0) {
                    peer.flush();
                    int expected = (n + 1) * 22;
                    await(() -> output.size() == expected);
                }
            }
            FrameCodec.write(ChatPayloads.message(first, "duplicate"), peer);
            peer.flush();
            assertTrue(closed.await(3, TimeUnit.SECONDS));
            assertEquals(500, d.snapshot().entries().size());
            assertEquals(501, d.snapshot().received());
            assertFalse(d.snapshot().available());
        }
    }
}
