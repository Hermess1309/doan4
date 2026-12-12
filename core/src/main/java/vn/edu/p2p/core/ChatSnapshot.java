package vn.edu.p2p.core;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Immutable per-session view. Timestamps are local, ACK does not imply a read receipt. */
public record ChatSnapshot(boolean available, long received, List<Entry> entries) {
    public static final ChatSnapshot UNAVAILABLE = new ChatSnapshot(false, 0, List.of());

    public ChatSnapshot {
        entries = List.copyOf(entries);
    }

    public enum Status { PENDING, SENT, DELIVERED, FAILED, RECEIVED }

    public record Entry(UUID id, String text, Instant time, Status status) {
        Entry with(Status next) {
            return new Entry(id, text, time, next);
        }

        @Override
        public String toString() {
            return "Entry[" + status + "]";
        }
    }
}
