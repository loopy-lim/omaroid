package dev.loopy.desktop;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** Real JNI decoder; only fixed public byte fixtures, no private data. */
public final class ZstdStreamTests {
    public static void main(String[] args) throws Exception {
        Class<?> decoder;
        try { decoder = Class.forName("dev.loopy.desktop.ZstdInputStream"); }
        catch (ClassNotFoundException e) { throw new AssertionError("native streaming Zstandard decoder is missing", e); }
        final int[] closes = {0};
        InputStream source = new FilterInputStream(Files.newInputStream(Path.of(args[1]))) {
            public void close() throws IOException { closes[0]++; super.close(); }
        };
        if (args[0].equals("fragment")) source = new FilterInputStream(source) {
            public int read(byte[] bytes, int offset, int size) throws IOException { return super.read(bytes, offset, Math.min(1, size)); }
        };
        InputStream input;
        try { input = (InputStream)decoder.getConstructor(InputStream.class, long.class).newInstance(source, Long.parseLong(args[2])); }
        catch (InvocationTargetException e) { throw new AssertionError("native decoder failed to open", e.getCause()); }
        boolean expectFailure = args[0].equals("reject") || args[0].equals("closed") || args[0].equals("interrupt");
        if (args[0].equals("closed")) { input.close(); input.close(); }
        if (args[0].equals("interrupt")) Thread.currentThread().interrupt();
        try (InputStream owned = input) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] bytes = new byte[997]; long count = 0; int got;
            try {
                while ((got = owned.read(bytes)) != -1) { hash.update(bytes, 0, got); count += got; }
            } catch (IOException e) {
                if (!expectFailure || args[0].equals("interrupt") && !(e instanceof java.io.InterruptedIOException)) throw e;
                System.out.println("PASS Zstd " + args[0]); return;
            }
            if (expectFailure) throw new AssertionError("invalid, interrupted or closed stream accepted");
            StringBuilder digest = new StringBuilder();
            for (byte value : hash.digest()) digest.append(String.format("%02x", value & 255));
            if (count != Long.parseLong(args[3]) || !digest.toString().equals(args[4])) throw new AssertionError("decoded bytes differ");
            System.out.println("PASS Zstd " + args[0]);
        } finally {
            if (closes[0] != 1) throw new AssertionError("owned source must close exactly once");
        }
    }
}
