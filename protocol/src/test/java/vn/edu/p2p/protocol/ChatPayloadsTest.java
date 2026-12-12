package vn.edu.p2p.protocol;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatPayloadsTest {
    private final UUID id = UUID.randomUUID();

    @Test
    void strictRoundTrip() throws Exception {
        for (String s : new String[]{"Tiếng Việt\n👋🌙", "a".repeat(16384), "🌍".repeat(4096)}) {
            var text = ChatPayloads.parse(FrameCodec.decode(FrameCodec.encode(ChatPayloads.message(id, s))));
            assertEquals(s, text.text());
            assertEquals(id, text.id());
            assertFalse(text.toString().contains(s));
        }
        assertEquals(id, ChatPayloads.parseAck(FrameCodec.decode(FrameCodec.encode(ChatPayloads.ack(id)))));
    }

    @Test
    void rejectBeforeReadingBodyAndRejectTruncation() throws Exception {
        for (int type : new int[]{16, 17}) {
            byte[] header = ByteBuffer.allocate(6).putInt(16403).put((byte) 1).put((byte) type).array();
            assertThrows(ProtocolException.class, () -> FrameCodec.read(new ByteArrayInputStream(header)));
        }
        byte[] frame = FrameCodec.encode(ChatPayloads.message(id, "hello"));
        assertThrows(EOFException.class, () -> FrameCodec.decode(Arrays.copyOf(frame, frame.length - 1)));
    }

    @Test
    void rejectsInvalidTextAndIdentifiers() throws Exception {
        for (String s : new String[]{null, "", " \n\t", "\u00a0", "\ud800", "🌍".repeat(4097), "a".repeat(16385)}) {
            assertThrows(ProtocolException.class, () -> ChatPayloads.message(id, s));
        }
        var bad = ChatPayloads.message(id, "x").payload();
        bad[16] = (byte) 0xc0;
        assertThrows(ProtocolException.class, () -> ChatPayloads.parse(new Message(MessageType.CHAT_MESSAGE, bad)));
        assertThrows(ProtocolException.class, () -> ChatPayloads.ack(new UUID(0, 0)));
        assertThrows(ProtocolException.class, () -> ChatPayloads.parseAck(new Message(MessageType.CHAT_ACK, new byte[16])));
        assertThrows(ProtocolException.class, () -> ChatPayloads.parseAck(new Message(MessageType.CHAT_ACK, bad)));
        assertThrows(ProtocolException.class, () -> ChatPayloads.parse(ChatPayloads.ack(id)));
    }
}
