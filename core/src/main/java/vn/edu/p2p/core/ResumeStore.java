package vn.edu.p2p.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import vn.edu.p2p.protocol.FilePayloads;

/** Process-local ownership of one resumable upload and one partially written download. */
public final class ResumeStore implements AutoCloseable {
    record Upload(Path source, String peer, FilePayloads.Offer offer) {}
    record Download(String peer, FilePayloads.Offer offer, FileIO.Incoming file, long offset) {}

    private Upload upload;
    private Download download;
    private boolean closed;


    synchronized Optional<Upload> findUpload(String peer) {
        return upload != null && upload.peer().equals(peer) ? Optional.of(upload) : Optional.empty();
    }

    synchronized void remember(Upload value) {
        if (!closed) {
            upload = value;
        }
    }

    synchronized void sent(FilePayloads.Offer offer) {
        if (upload != null && upload.offer().equals(offer)) {
            upload = null;
        }
    }

    synchronized Optional<Path> destination(String peer, FilePayloads.Offer offer) {
        return matches(peer, offer) ? Optional.of(download.file().target) : Optional.empty();
    }

    synchronized Download take(String peer, FilePayloads.Offer offer, Path destination) {
        if (!matches(peer, offer) || !download.file().target.equals(destination.toAbsolutePath().normalize())) {
            return null;
        }
        var saved = download;
        download = null;
        return saved;
    }

    private boolean matches(String peer, FilePayloads.Offer offer) {
        return download != null && download.peer().equals(peer) && download.offer().equals(offer);
    }

    boolean retain(Download value) {
        Download previous;
        synchronized (this) {
            if (closed) {
                return false;
            }
            previous = download;
            download = value;
        }
        release(previous);
        return true;
    }

    @Override
    public void close() {
        Download previous;
        synchronized (this) {
            closed = true;
            upload = null;
            previous = download;
            download = null;
        }
        release(previous);
    }

    private static void release(Download previous) {
        if (previous != null) {
            try {
                previous.file().close();
            } catch (IOException ignored) {
                // Keep cleanup best-effort. A partial file is never published by this path.
            }
        }
    }
}
