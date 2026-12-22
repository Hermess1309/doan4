package vn.edu.p2p.core;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import vn.edu.p2p.crypto.PeerTlsSession;
import vn.edu.p2p.protocol.FilePayloads;
import vn.edu.p2p.protocol.FrameCodec;
import vn.edu.p2p.protocol.Message;
import vn.edu.p2p.protocol.MessageType;
import vn.edu.p2p.protocol.ProtocolException;

/** Verified file transfer. Reusable sessions allow successive files with one operation at a time. */
public final class TransferSession implements AutoCloseable {
    private final PeerTlsSession tls;
    private boolean used;
    private boolean negotiating;
    private boolean closed;
    private volatile SessionDispatcher dispatcher;
    private volatile boolean reusableTransfers;
    private volatile boolean resumeTransfers;
    private boolean decided;
    private FilePayloads.Offer incoming;
    private boolean incomingResume;
    private InputStream input;
    private OutputStream output;

    TransferSession(PeerTlsSession tls) {
        this.tls = tls;
    }

    public SessionInfo info() {
        var value = tls.info();
        return new SessionInfo(value.sessionId(), SessionInfo.State.valueOf(value.state().name()),
                value.localFingerprint(), value.remoteFingerprint(), value.protocol(), value.cipherSuite());
    }

    public SessionInfo verify(UUID sessionId, String trustedFingerprint) throws IOException {
        return verify(sessionId, trustedFingerprint, false, false, false, 0);
    }

    public SessionInfo verifyWithChat(UUID sessionId, String trustedFingerprint) throws IOException {
        return verify(sessionId, trustedFingerprint, true, false, false, 0);
    }

    public SessionInfo verifyWithReusableTransfers(UUID sessionId, String trustedFingerprint) throws IOException {
        return verify(sessionId, trustedFingerprint, true, true, false, 0);
    }

    /** Idle timeout override for the negotiated reusable application session, after mutual TLS. */
    public SessionInfo verifyWithReusableTransfers(UUID sessionId, String trustedFingerprint, int idleTimeoutMillis)
            throws IOException {
        if (idleTimeoutMillis <= 0) {
            throw new IllegalArgumentException("Idle timeout must be positive");
        }
        return verify(sessionId, trustedFingerprint, true, true, false, idleTimeoutMillis);
    }

    public SessionInfo verifyWithResume(UUID sessionId, String trustedFingerprint, int idleTimeoutMillis)
            throws IOException {
        if (idleTimeoutMillis <= 0) {
            throw new IllegalArgumentException("Idle timeout must be positive");
        }
        return verify(sessionId, trustedFingerprint, true, true, true, idleTimeoutMillis);
    }

    private SessionInfo verify(UUID id, String pin, boolean chat, boolean reusable, boolean resume, int idleTimeoutMillis)
            throws IOException {
        synchronized (this) {
            if (negotiating || closed || dispatcher != null || used) {
                throw new IOException("Session unavailable");
            }
            negotiating = true;
        }
        try {
            if (resume) {
                tls.verifyWithResume(id, pin);
            } else if (reusable) {
                tls.verifyWithReusableTransfers(id, pin);
            } else {
                tls.verify(id, pin, chat);
            }
            synchronized (this) {
                if (closed) {
                    throw new IOException("Session closed");
                }
                if (tls.chatNegotiated()) {
                    openStreams();
                    boolean reusableNegotiated = tls.reusableTransfersNegotiated();
                    int defaultTimeout = tls.useDuplexDeadline();
                    int idleTimeout = reusableNegotiated && idleTimeoutMillis > 0 ? idleTimeoutMillis : defaultTimeout;
                    boolean canResume = tls.resumeNegotiated();
                    dispatcher = new SessionDispatcher(input, output, this::abort, idleTimeout, reusableNegotiated,
                            canResume);
                    reusableTransfers = reusableNegotiated;
                    resumeTransfers = canResume;
                    dispatcher.start();
                }
                return info();
            }
        } finally {
            synchronized (this) {
                negotiating = false;
            }
        }
    }

    private void abort() {
        try {
            tls.abort();
        } catch (IOException ignored) {
            // Dispatcher is already terminal.
        }
    }

    public UUID sendChat(String text) throws IOException {
        var active = dispatcher;
        if (active == null) {
            throw new IOException("Verified chat required");
        }
        return active.enqueue(text);
    }

    public ChatSnapshot chatSnapshot() {
        var active = dispatcher;
        return active == null ? ChatSnapshot.UNAVAILABLE : active.snapshot();
    }

    public boolean supportsReusableTransfers() {
        return reusableTransfers;
    }

    public boolean canStartFileTransfer() {
        return reusableTransfers && dispatcher.canStartFile()
                && info().state() == SessionInfo.State.VERIFIED;
    }

    private synchronized void begin() throws IOException {
        // M2 enforces verification; never create application streams before it succeeds.
        if (used || negotiating || closed) {
            throw new IOException("Only one file operation is permitted per connection");
        }
        if (dispatcher == null) {
            openStreams();
        }
        used = true;
    }

    private void openStreams() throws IOException {
        input = new BufferedInputStream(tls.input(), FilePayloads.CHUNK_BYTES);
        output = new BufferedOutputStream(tls.output(), FilePayloads.CHUNK_BYTES);
    }

    public Optional<Path> interruptedUploadSource(ResumeStore store) {
        return resumeTransfers ? info().remoteFingerprint().flatMap(store::findUpload).map(ResumeStore.Upload::source)
                : Optional.empty();
    }

    public Optional<Path> resumeDestination(FileOffer offer, ResumeStore store) {
        if (!resumeTransfers || !offer.resumeRequested()) {
            return Optional.empty();
        }
        var descriptor = new FilePayloads.Offer(offer.transferId(), offer.fileName(), offer.size(), offer.sha256());
        return info().remoteFingerprint().flatMap(pin -> store.destination(pin, descriptor));
    }

    public TransferResult resume(ResumeStore store, Consumer<TransferProgress> callback) throws IOException {
        String peer = resumeTransfers ? info().remoteFingerprint().orElse("") : "";
        var saved = store.findUpload(peer)
                .orElseThrow(() -> new IOException("Không có tệp dở của đối tác đã xác minh."));
        return send(saved.source(), store, saved, callback);
    }

    public TransferResult send(Path source, Consumer<TransferProgress> callback) throws IOException {
        return send(source, null, callback);
    }

    public TransferResult send(Path source, ResumeStore store, Consumer<TransferProgress> callback) throws IOException {
        return send(source, store, null, callback);
    }

    private TransferResult send(Path source, ResumeStore store, ResumeStore.Upload prior,
            Consumer<TransferProgress> callback) throws IOException {
        UUID id = prior == null ? UUID.randomUUID() : prior.offer().id();
        if (reusableTransfers) {
            dispatcher.startOutgoingFile(id);
        } else {
            begin();
        }
        long count = 0;
        ProgressReporter progress = null;
        boolean keepConnection = false;
        try {
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Expected a regular source file");
            }
            try (var file = FileChannel.open(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
                long size = file.size();
                if (size > FilePayloads.MAX_FILE_BYTES) {
                    throw new IOException("Source exceeds file size limit");
                }
                progress = new ProgressReporter(id, size, TransferProgress.Direction.SEND, callback);
                progress.update(TransferProgress.State.HASHING, 0);
                String hash = FileIO.hash(file, size);
                var offer = new FilePayloads.Offer(id, source.getFileName().toString(), size, hash);
                if (prior != null && !prior.offer().equals(offer)) {
                    throw new IOException("Tệp nguồn đã thay đổi từ lần gửi trước.");
                }
                if (resumeTransfers && store != null) {
                    store.remember(new ResumeStore.Upload(source.toAbsolutePath(), info().remoteFingerprint().orElseThrow(),
                            offer));
                }
                write(prior == null ? FilePayloads.offer(offer) : FilePayloads.resumeOffer(offer));
                progress.update(TransferProgress.State.OFFERED, 0);
                Message response = read();
                if (response.type() == MessageType.RESUME_REQUEST) {
                    var request = FilePayloads.parseResumeRequest(response);
                    if (!resumeTransfers || prior == null || !request.id().equals(id) || request.offset() >= size
                            || !FileIO.sameHash(request.prefixHash(), FileIO.prefixHash(file, request.offset()))) {
                        throw new ProtocolException("Resume offset or file prefix mismatch");
                    }
                    count = request.offset();
                    write(FilePayloads.resumeResponse(new FilePayloads.ResumeResponse(id, count)));
                } else {
                    if (!FilePayloads.controlId(response).equals(id)) {
                        throw new ProtocolException("Transfer ID mismatch");
                    }
                    if (response.type() == MessageType.REJECT) {
                        if (store != null && prior == null) {
                            store.sent(offer);
                        }
                        progress.update(TransferProgress.State.REJECTED, 0);
                        throw new TransferRejectedException();
                    }
                    if (prior != null || response.type() != MessageType.ACCEPT) {
                        throw new ProtocolException("Peer did not accept offer");
                    }
                }
                var digest = FileIO.prefixDigest(file, count);
                progress.update(TransferProgress.State.TRANSFERRING, count);
                var buffer = ByteBuffer.allocate(FilePayloads.CHUNK_BYTES);
                int length;
                while ((length = file.read(buffer)) != -1) {
                    if (length == 0) {
                        continue;
                    }
                    if (length > size - count) {
                        throw new IOException("Source file size changed");
                    }
                    byte[] data = Arrays.copyOf(buffer.array(), length);
                    digest.update(data);
                    write(FilePayloads.chunk(new FilePayloads.Chunk(id, count, data)));
                    count += length;
                    progress.update(TransferProgress.State.TRANSFERRING, count);
                    buffer.clear();
                }
                String actual = HexFormat.of().withUpperCase().formatHex(digest.digest());
                if (count != size || file.size() != size || !FileIO.sameHash(hash, actual)) {
                    throw new IOException("Source file changed during transfer");
                }
                progress.update(TransferProgress.State.VERIFYING, count);
                write(FilePayloads.complete(new FilePayloads.Completion(id, size, actual)));
                var confirmation = FilePayloads.parseComplete(read());
                if (!confirmation.id().equals(id) || confirmation.size() != size
                        || !FileIO.sameHash(hash, confirmation.sha256())) {
                    throw new ProtocolException("Invalid receiver completion confirmation");
                }
                if (store != null) {
                    store.sent(offer);
                }
                progress.update(TransferProgress.State.COMPLETED, count);
                keepConnection = true;
                return new TransferResult(id, size, actual, Optional.empty());
            }
        } catch (IOException | RuntimeException failed) {
            keepConnection = failed instanceof TransferRejectedException;
            if (progress != null && !keepConnection) {
                progress.update(TransferProgress.State.FAILED, count);
            }
            if (failed instanceof IOException io) {
                throw io;
            }
            throw new IOException("File send failed", failed);
        } finally {
            finishFile(id, keepConnection);
        }
    }

    public FileOffer receiveOffer() throws IOException {
        if (!reusableTransfers) {
            begin();
        }
        try {
            var request = reusableTransfers ? dispatcher.nextOffer()
                    : new SessionDispatcher.IncomingOffer(
                            FilePayloads.parseOffer(dispatcher == null ? read() : dispatcher.readFile(true)), false);
            var offer = request.offer();
            synchronized (this) {
                if (closed || incoming != null) {
                    throw new ProtocolException("Cannot install file offer in current session");
                }
                incoming = offer;
                incomingResume = request.resumeRequested();
                decided = false;
            }
            return new FileOffer(offer.id(), offer.name(), offer.size(), offer.sha256(), request.resumeRequested());
        } catch (IOException | RuntimeException failed) {
            try {
                close();
            } catch (IOException closing) {
                failed.addSuppressed(closing);
            }
            if (failed instanceof IOException io) {
                throw io;
            }
            throw new IOException("Invalid file offer", failed);
        }
    }

    public void reject(UUID transferId) throws IOException {
        requireOffer(transferId);
        boolean rejected = false;
        try {
            write(FilePayloads.control(MessageType.REJECT, transferId));
            rejected = true;
        } finally {
            finishFile(transferId, rejected);
        }
    }

    public TransferResult accept(UUID transferId, Path destination, Consumer<TransferProgress> callback)
            throws IOException {
        return accept(transferId, destination, null, callback);
    }

    public TransferResult accept(UUID transferId, Path destination, ResumeStore store,
            Consumer<TransferProgress> callback) throws IOException {
        requireOffer(transferId);
        var offer = incoming;
        var progress = new ProgressReporter(transferId, offer.size(), TransferProgress.Direction.RECEIVE, callback);
        String peer = resumeTransfers ? info().remoteFingerprint().orElseThrow() : "";
        boolean checkpointEnabled = resumeTransfers && store != null;
        boolean keepConnection = false;
        boolean retained = false;
        long count = 0;
        FileIO.Incoming file = null;
        try {
            var saved = checkpointEnabled && incomingResume ? store.take(peer, offer, destination) : null;
            if (incomingResume && saved == null) {
                write(FilePayloads.control(MessageType.REJECT, transferId));
                keepConnection = true;
                throw new TransferRejectedException();
            }
            file = saved == null ? new FileIO.Incoming(destination) : saved.file();
            if (saved != null) {
                count = saved.offset();
                if (count <= 0 || count >= offer.size() || file.channel.size() != count) {
                    throw new ProtocolException("Saved partial file changed");
                }
                var prefix = FileIO.prefixHash(file.channel, count);
                write(FilePayloads.resumeRequest(new FilePayloads.ResumeRequest(transferId, count, prefix)));
                var response = FilePayloads.parseResumeResponse(read());
                if (!response.id().equals(transferId) || response.offset() != count) {
                    throw new ProtocolException("Resume confirmation mismatch");
                }
            } else {
                write(FilePayloads.control(MessageType.ACCEPT, transferId));
            }
            progress.update(TransferProgress.State.TRANSFERRING, count);
            while (true) {
                Message message;
                try {
                    message = read();
                } catch (IOException disconnected) {
                    if (checkpointEnabled && !(disconnected instanceof ProtocolException)
                            && !(disconnected.getCause() instanceof ProtocolException)
                            && count > 0 && count < offer.size()) {
                        file.channel.force(false);
                        retained = store.retain(new ResumeStore.Download(peer, offer, file, count));
                    }
                    throw disconnected;
                }
                if (message.type() == MessageType.COMPLETE) {
                    var complete = FilePayloads.parseComplete(message);
                    if (!complete.id().equals(transferId) || count != incoming.size()
                            || complete.size() != count || !FileIO.sameHash(incoming.sha256(), complete.sha256())) {
                        throw new ProtocolException("Incomplete or inconsistent transfer");
                    }
                    break;
                }
                var chunk = FilePayloads.parseChunk(message);
                byte[] bytes = chunk.data();
                if (!chunk.id().equals(transferId) || chunk.offset() != count
                        || bytes.length > incoming.size() - count) {
                    throw new ProtocolException("Invalid chunk identity, offset or size");
                }
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    file.channel.write(buffer);
                }
                count += bytes.length;
                progress.update(TransferProgress.State.TRANSFERRING, count);
            }
            progress.update(TransferProgress.State.VERIFYING, count);
            file.channel.force(true);
            String actual = FileIO.hash(file.channel, count);
            if (!FileIO.sameHash(incoming.sha256(), actual)) {
                throw new IOException("Received file SHA-256 mismatch");
            }
            Path published = file.publish();
            write(FilePayloads.complete(new FilePayloads.Completion(transferId, count, actual)));
            progress.update(TransferProgress.State.COMPLETED, count);
            keepConnection = true;
            return new TransferResult(transferId, count, actual, Optional.of(published));
        } catch (IOException | RuntimeException failed) {
            if (!(failed instanceof TransferRejectedException)) {
                keepConnection = false;
                progress.update(TransferProgress.State.FAILED, count);
            }
            if (failed instanceof IOException io) {
                throw io;
            }
            throw new IOException("File receive failed", failed);
        } finally {
            try {
                if (file != null && !retained) {
                    file.close();
                }
            } finally {
                finishFile(transferId, keepConnection);
            }
        }
    }

    private void finishFile(UUID id, boolean keepConnection) throws IOException {
        if (!reusableTransfers || !keepConnection) {
            close();
            return;
        }
        synchronized (this) {
            if (incoming != null && id.equals(incoming.id())) {
                incoming = null;
                decided = false;
            }
        }
        try {
            dispatcher.releaseFile(id);
        } catch (IOException invalid) {
            try {
                close();
            } catch (IOException closing) {
                invalid.addSuppressed(closing);
            }
            throw invalid;
        }
    }

    private synchronized void requireOffer(UUID transferId) throws IOException {
        if (decided || incoming == null || !incoming.id().equals(transferId) || info().state() != SessionInfo.State.VERIFIED) {
            throw new IOException("No matching pending offer");
        }
        decided = true; // Consume the decision atomically; a second accept/reject cannot run concurrently.
    }

    private Message read() throws IOException {
        if (dispatcher != null) {
            return dispatcher.readFile(false);
        }
        return FrameCodec.read(input).orElseThrow(() -> new EOFException("Peer disconnected before completion"));
    }

    private void write(Message message) throws IOException {
        if (dispatcher != null) {
            dispatcher.write(message);
            return;
        }
        FrameCodec.write(message, output);
        output.flush();
    }

    @Override
    public void close() throws IOException {
        // Never close the BufferedOutputStream here: close would flush buffered data after failure.
        synchronized (this) {
            closed = true;
            if (dispatcher != null) {
                dispatcher.stop(new IOException("Session closed"));
            }
        }
        if (dispatcher != null && dispatcher.writing()) {
            // A blocked TLS writer may own JSSE's write lock. Closing TCP first wakes it.
            tls.abort();
        } else {
            tls.close();
        }
    }
}
