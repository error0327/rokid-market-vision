package dev.marketvision.link;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class RelayProtocol {
    private static final int REQUEST_LIMIT = 32 * 1024;
    private static final int RESPONSE_LIMIT = 1024 * 1024;

    private RelayProtocol() {}

    public static boolean credential(String text) {
        return text != null && text.matches("[A-Za-z0-9_-]{43}");
    }

    public record Request(String method, String path, String token, String body) {
        public boolean pairing() {
            return "POST".equals(method) && "/pair".equals(path) && body.isEmpty() && credential(token);
        }

        public boolean wearable() {
            if (!credential(token)) return false;
            return switch (method) {
                case "GET" -> body.isEmpty() && ("/session".equals(path)
                    || path.matches("/lookup/[0-9]{8,14}\\?details=(true|false)"));
                case "POST" -> !body.isEmpty() && ("/identify".equals(path) || "/research".equals(path) || "/activity".equals(path));
                case "DELETE" -> body.isEmpty() && "/session".equals(path);
                default -> false;
            };
        }

        public static Request read(InputStream stream) throws IOException {
            var input = new DataInputStream(stream);
            return new Request(input.readUTF(), input.readUTF(), input.readUTF(), readBody(input, REQUEST_LIMIT));
        }

        public void write(OutputStream stream) throws IOException {
            var output = new DataOutputStream(stream);
            output.writeUTF(method);
            output.writeUTF(path);
            output.writeUTF(token);
            writeBody(output, body, REQUEST_LIMIT);
            output.flush();
        }

        @Override public String toString() { return "Relay request"; }
    }

    public record Response(int status, String body) {
        public static Response read(InputStream stream) throws IOException {
            var input = new DataInputStream(stream);
            return new Response(input.readUnsignedShort(), readBody(input, RESPONSE_LIMIT));
        }

        public void write(OutputStream stream) throws IOException {
            var output = new DataOutputStream(stream);
            output.writeShort(status);
            writeBody(output, body, RESPONSE_LIMIT);
            output.flush();
        }

        @Override public String toString() { return "Relay response " + status; }
    }

    private static String readBody(DataInputStream input, int limit) throws IOException {
        int length = input.readInt();
        if (length < 0 || length > limit) throw new IOException("Invalid relay message length");
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeBody(DataOutputStream output, String body, int limit) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > limit) throw new IOException("Relay message exceeds limit");
        output.writeInt(bytes.length);
        output.write(bytes);
    }
}
