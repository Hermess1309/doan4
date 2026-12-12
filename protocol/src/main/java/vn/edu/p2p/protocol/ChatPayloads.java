package vn.edu.p2p.protocol;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Strict wire format. Identity and time are properties of the receiving endpoint. */
public final class ChatPayloads {
    public static final int MAX_BYTES = 16 * 1024;
    static final int ID_BYTES = 16;

    private ChatPayloads() {}

    public record Text(UUID id, String text) {
        @Override
        public String toString() {
            return "Text[redacted]";
        }
    }

    private static UUID valid(UUID id) throws ProtocolException {
        if (id == null || id.version() != 4 || id.variant() != 2) {
            throw new ProtocolException("Invalid chat identifier");
        }
        return id;
    }

    private static void check(String text) throws ProtocolException {
        if (text == null || text.length() > MAX_BYTES || text.codePoints().allMatch(
                c -> Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.getType(c) == Character.FORMAT)) {
            throw new ProtocolException("Empty or oversized chat");
        }
    }

    private static ByteBuffer header(UUID id, int size) throws ProtocolException {
        valid(id);
        return ByteBuffer.allocate(ID_BYTES + size)
                .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }

    public static Message message(UUID id, String text) throws ProtocolException {
        check(text);
        try {
            var bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
            if (bytes.remaining() > MAX_BYTES) {
                throw new ProtocolException("Oversized chat");
            }
            return new Message(MessageType.CHAT_MESSAGE, header(id, bytes.remaining()).put(bytes).array());
        } catch (CharacterCodingException bad) {
            throw new ProtocolException("Invalid Unicode");
        }
    }

    public static Text parse(Message message) throws ProtocolException {
        if (message.type() != MessageType.CHAT_MESSAGE || message.payloadLength() <= ID_BYTES
                || message.payloadLength() > ID_BYTES + MAX_BYTES) {
            throw new ProtocolException("Invalid chat payload");
        }
        var bytes = ByteBuffer.wrap(message.payload());
        var id = valid(new UUID(bytes.getLong(), bytes.getLong()));
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(bytes).toString();
            check(text);
            return new Text(id, text);
        } catch (CharacterCodingException bad) {
            throw new ProtocolException("Invalid UTF-8");
        }
    }

    public static Message ack(UUID id) throws ProtocolException {
        return new Message(MessageType.CHAT_ACK, header(id, 0).array());
    }

    public static UUID parseAck(Message message) throws ProtocolException {
        if (message.type() != MessageType.CHAT_ACK || message.payloadLength() != ID_BYTES) {
            throw new ProtocolException("Invalid chat acknowledgement");
        }
        var bytes = ByteBuffer.wrap(message.payload());
        return valid(new UUID(bytes.getLong(), bytes.getLong()));
    }
}
