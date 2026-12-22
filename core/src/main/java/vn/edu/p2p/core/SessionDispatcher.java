package vn.edu.p2p.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import vn.edu.p2p.core.ChatSnapshot.Entry;
import vn.edu.p2p.core.ChatSnapshot.Status;
import vn.edu.p2p.protocol.ChatPayloads;
import vn.edu.p2p.protocol.FilePayloads;
import vn.edu.p2p.protocol.FrameCodec;
import vn.edu.p2p.protocol.Message;
import vn.edu.p2p.protocol.MessageType;
import vn.edu.p2p.protocol.ProtocolException;

/** One reader per negotiated TLS connection. No stream I/O while holding the state monitor. */
final class SessionDispatcher {
    private static final long WRITE_LIMIT = TimeUnit.SECONDS.toNanos(30);
    private final ReentrantLock wire = new ReentrantLock(true);
    private final ArrayBlockingQueue<Message> files = new ArrayBlockingQueue<>(8);
    private final boolean reusableTransfers;
    private final boolean resumeTransfers;
    record IncomingOffer(FilePayloads.Offer offer, boolean resumeRequested) {}

    private final ArrayBlockingQueue<IncomingOffer> offers = new ArrayBlockingQueue<>(1);
    private UUID activeFile;
    private boolean receivingFile;
    private final ArrayBlockingQueue<Message> outgoing = new ArrayBlockingQueue<>(64);
    private final Map<UUID, Entry> history = new LinkedHashMap<>();
    private final Set<UUID> seen = new HashSet<>();
    private final Map<UUID, Long> pending = new HashMap<>();
    private final InputStream input;
    private final OutputStream output;
    private final Runnable abort;
    private final Thread reader = Thread.ofVirtual().name("peer-reader").unstarted(this::readLoop);
    private final Thread writer = Thread.ofVirtual().name("peer-chat").unstarted(this::writeLoop);
    private final Thread timer = Thread.ofVirtual().name("peer-deadlines").unstarted(this::watch);
    private volatile IOException terminal;
    private final long idleNanos;
    private volatile long lastActivity = System.nanoTime();
    private volatile long writingSince;
    private long received;
    private int historyBytes;
    private UUID sending;
    private boolean earlyAck;
    private ChatSnapshot cached;

    SessionDispatcher(InputStream input, OutputStream output, Runnable abort, int idleMillis) {
        this(input, output, abort, idleMillis, false);
    }

    SessionDispatcher(InputStream input, OutputStream output, Runnable abort, int idleMillis, boolean reusableTransfers) {
        this(input, output, abort, idleMillis, reusableTransfers, false);
    }

    SessionDispatcher(InputStream input, OutputStream output, Runnable abort, int idleMillis,
            boolean reusableTransfers, boolean resumeTransfers) {
        this.reusableTransfers = reusableTransfers;
        this.resumeTransfers = resumeTransfers;
        this.idleNanos = TimeUnit.MILLISECONDS.toNanos(idleMillis);
        this.input = input;
        this.output = output;
        this.abort = abort;
    }

    void start() {
        timer.start();
        writer.start();
        reader.start();
    }

    synchronized ChatSnapshot snapshot() {
        if (cached == null) {
            cached = new ChatSnapshot(terminal == null, received, List.copyOf(history.values()));
        }
        return cached;
    }

    private void remember(Entry entry) throws IOException {
        if (seen.size() >= 65536 || !seen.add(entry.id())) {
            throw new ProtocolException("Duplicate ID or session message limit");
        }
        int bytes = entry.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        // At most 32 entries (512 KiB) can be pending. Never evict an undecided message.
        var entries = history.values().iterator();
        while (history.size() >= 500 || historyBytes + bytes > 1024 * 1024) {
            var oldest = entries.next();
            if (!pending.containsKey(oldest.id())) {
                historyBytes -= oldest.text().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                entries.remove();
            }
        }
        historyBytes += bytes;
        history.put(entry.id(), entry);
        cached = null;
    }

    synchronized UUID enqueue(String text) throws IOException {
        if (terminal != null || pending.size() >= 32 || outgoing.remainingCapacity() == 0) {
            throw new IOException("Chat closed or busy");
        }
        UUID id = UUID.randomUUID();
        Message frame = ChatPayloads.message(id, text);
        remember(new Entry(id, text, Instant.now(), Status.PENDING));
        pending.put(id, 0L);
        outgoing.add(frame);
        return id;
    }

    private synchronized void incoming(ChatPayloads.Text text) throws IOException {
        if (terminal != null) {
            return;
        }
        remember(new Entry(text.id(), text.text(), Instant.now(), Status.RECEIVED));
        received++;
        if (!outgoing.offer(ChatPayloads.ack(text.id()))) {
            throw new IOException("Chat acknowledgement queue full");
        }
    }

    private void status(UUID id, Status next) {
        history.put(id, history.get(id).with(next));
        cached = null;
        if (next != Status.SENT) {
            pending.remove(id);
        }
    }

    private synchronized void acknowledge(UUID id) {
        if (id.equals(sending)) {
            earlyAck = true; // Reader may win the race with flush returning.
        } else if (pending.getOrDefault(id, 0L) != 0) {
            status(id, Status.DELIVERED);
        }
        // Unsolicited, queued, expired or duplicate ACKs cannot advance any other message.
    }

    private void readLoop() {
        try {
            while (terminal == null) {
                Message frame = FrameCodec.read(input).orElseThrow(() -> new EOFException("Peer disconnected"));
                lastActivity = System.nanoTime();
                switch (frame.type()) {
                    case CHAT_MESSAGE -> incoming(ChatPayloads.parse(frame));
                    case CHAT_ACK -> acknowledge(ChatPayloads.parseAck(frame));
                    case OFFER -> {
                        if (reusableTransfers) {
                            handleOffer(FilePayloads.parseOffer(frame), false);
                        } else {
                            queueFile(frame);
                        }
                    }
                    case RESUME_OFFER -> {
                        if (!resumeTransfers) {
                            throw new ProtocolException("Resume was not negotiated");
                        }
                        handleOffer(FilePayloads.parseResumeOffer(frame), true);
                    }
                    case ACCEPT, REJECT, CHUNK, COMPLETE -> queueFile(frame);
                    case RESUME_REQUEST, RESUME_RESPONSE -> {
                        if (!resumeTransfers) {
                            throw new ProtocolException("Resume was not negotiated");
                        }
                        queueFile(frame);
                    }
                    default -> throw new ProtocolException("Unexpected frame on chat session");
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException failed) {
            fail(failed);
        }
    }

    synchronized boolean canStartFile() {
        return terminal == null && activeFile == null;
    }

    synchronized void startOutgoingFile(UUID id) throws IOException {
        if (!canStartFile()) {
            throw new IOException("Phiên đang bận hoặc đã đóng.");
        }
        activeFile = id;
        receivingFile = false;
    }

    private synchronized void handleOffer(FilePayloads.Offer offer, boolean resumeRequested) throws IOException {
        if (terminal != null) {
            return;
        }
        if (activeFile != null) {
            if (offer.id().equals(activeFile)) {
                throw new ProtocolException("Duplicate active file ID");
            }
            if (!outgoing.offer(FilePayloads.control(MessageType.REJECT, offer.id()))) {
                throw new IOException("File response queue full");
            }
            return;
        }
        activeFile = offer.id();
        receivingFile = true;
        if (!offers.offer(new IncomingOffer(offer, resumeRequested))) {
            throw new ProtocolException("File offer already pending");
        }
    }

    IncomingOffer nextOffer() throws IOException {
        try {
            while (terminal == null) {
                var offer = offers.poll(100, TimeUnit.MILLISECONDS);
                if (offer != null && terminal == null) {
                    return offer;
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Waiting for file offer was interrupted");
        }
        throw new IOException("File channel closed", terminal);
    }

    synchronized void releaseFile(UUID id) throws IOException {
        if (!id.equals(activeFile) || !files.isEmpty()) {
            throw new ProtocolException("Unexpected file data at end of transfer");
        }
        activeFile = null;
    }

    private void queueFile(Message frame) throws IOException, InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            synchronized (this) {
                if (terminal != null) {
                    return;
                }
                if (reusableTransfers && (activeFile == null
                        || (receivingFile && (frame.type() == MessageType.ACCEPT || frame.type() == MessageType.REJECT
                                || frame.type() == MessageType.RESUME_REQUEST))
                        || (!receivingFile && (frame.type() == MessageType.CHUNK
                                || frame.type() == MessageType.RESUME_RESPONSE)))) {
                    throw new ProtocolException("Unexpected file frame without a matching operation");
                }
                if (files.offer(frame)) {
                    return;
                }
            }
            if (System.nanoTime() >= until) {
                throw new IOException("File inbox stalled");
            }
            Thread.sleep(10);
        }
    }

    Message readFile(boolean awaitingOffer) throws IOException {
        long since = System.nanoTime();
        try {
            while (true) {
                // A terminal COMPLETE or REJECT may already be buffered when EOF arrives.
                IOException end = terminal;
                Message message = files.poll(100, TimeUnit.MILLISECONDS);
                if (message != null) {
                    return message;
                }
                if (!awaitingOffer && System.nanoTime() - since >= idleNanos) {
                    throw new java.net.SocketTimeoutException("No file response");
                }
                if (end != null) {
                    throw new IOException("File channel closed", end);
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("File read interrupted");
        }
    }

    private void writeLoop() {
        try {
            while (terminal == null) {
                write(outgoing.take());
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException failure) {
            fail(failure);
        }
    }

    void write(Message frame) throws IOException {
        wire.lock();
        try {
            UUID id = frame.type() == MessageType.CHAT_MESSAGE ? ChatPayloads.parse(frame).id() : null;
            synchronized (this) {
                if (terminal != null) {
                    throw new IOException("Session closed");
                }
                sending = id;
                earlyAck = false;
            }
            writingSince = System.nanoTime();
            FrameCodec.write(frame, output);
            output.flush();
            lastActivity = System.nanoTime();
            synchronized (this) {
                if (id != null && terminal == null) {
                    pending.put(id, System.nanoTime());
                    status(id, earlyAck ? Status.DELIVERED : Status.SENT);
                }
                sending = null;
            }
        } finally {
            writingSince = 0;
            wire.unlock();
        }
    }

    synchronized void expire(long now) {
        for (var id : List.copyOf(pending.keySet())) {
            long sent = pending.get(id);
            if (sent != 0 && now - sent >= TimeUnit.SECONDS.toNanos(15)) {
                status(id, Status.FAILED);
            }
        }
    }

    private void watch() {
        try {
            while (terminal == null) {
                Thread.sleep(250);
                long start = writingSince;
                long now = System.nanoTime();
                if (now - lastActivity >= idleNanos) {
                    fail(new java.net.SocketTimeoutException("Idle connection"));
                    return;
                }
                if (start != 0 && now - start >= WRITE_LIMIT) {
                    fail(new IOException("Write deadline exceeded"));
                    return;
                }
                expire(now);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void fail(IOException reason) {
        if (stop(reason)) {
            abort.run();
        }
    }

    boolean writing() {
        return wire.isLocked();
    }

    synchronized boolean stop(IOException reason) {
        if (terminal != null) {
            return false;
        }
        terminal = reason;
        for (UUID id : List.copyOf(pending.keySet())) {
            status(id, Status.FAILED);
        }
        cached = null;
        sending = null;
        outgoing.clear();
        offers.clear();
        seen.clear();
        timer.interrupt();
        writer.interrupt();
        return true;
    }
}
