package dev.loopy.desktop;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Objects;

/** Owned, bounded streaming decoder for the external Arch rootfs. */
public final class ZstdInputStream extends InputStream {
    public static final long MAX_DECODED_BYTES = 16L * 1024 * 1024 * 1024;
    private static final int WINDOW_LOG_MAX = 27;
    private static boolean libraryLoaded;
    private final InputStream source;
    private final long byteLimit;
    private final byte[] compressed = new byte[65536];
    private final byte[] decoded = new byte[65536];
    private long handle, decodedBytes;
    private int inputOffset, inputEnd, outputOffset, outputEnd;
    private boolean eof, frameComplete, closed;

    public ZstdInputStream(InputStream source, long maxDecodedBytes) throws IOException {
        this.source = Objects.requireNonNull(source, "source");
        byteLimit = maxDecodedBytes;
        try {
            if (maxDecodedBytes < 0 || maxDecodedBytes > MAX_DECODED_BYTES)
                throw new IOException("Zstandard decoded byte budget is invalid");
            loadLibrary();
            handle = create(WINDOW_LOG_MAX);
            if (handle == 0) throw new IOException("Zstandard decoder allocation failed");
        } catch (IOException | RuntimeException failure) {
            try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static synchronized void loadLibrary() throws IOException {
        if (libraryLoaded) return;
        try { System.loadLibrary("loopy_zstd"); libraryLoaded = true; }
        catch (LinkageError unavailable) { throw new IOException("Bundled Zstandard decoder is unavailable", unavailable); }
    }

    @Override public synchronized int read() throws IOException {
        byte[] one = new byte[1];
        return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
    }

    @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
        Objects.requireNonNull(bytes, "bytes");
        if (offset < 0 || length < 0 || offset > bytes.length - length) throw new IndexOutOfBoundsException();
        if (closed) throw new IOException("Zstandard stream is closed");
        if (length == 0) return 0;
        try {
            checkInterrupted();
            if (outputOffset == outputEnd && !refill()) return -1;
            int count = Math.min(length, outputEnd - outputOffset);
            System.arraycopy(decoded, outputOffset, bytes, offset, count);
            outputOffset += count;
            return count;
        } catch (IOException failure) {
            try { close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private boolean refill() throws IOException {
        outputOffset = outputEnd = 0;
        while (true) {
            checkInterrupted();
            if (inputOffset == inputEnd && !eof) {
                inputOffset = 0;
                inputEnd = source.read(compressed);
                if (inputEnd == 0) {
                    int one = source.read();
                    if (one >= 0) { compressed[0] = (byte)one; inputEnd = 1; }
                    else inputEnd = -1;
                }
                if (inputEnd == -1) { inputEnd = 0; eof = true; }
            }
            if (eof && inputOffset == inputEnd && frameComplete) return false;
            int remaining = inputEnd - inputOffset;
            long state = decode(handle, compressed, inputOffset, remaining, decoded);
            int consumed = (int)((state >>> 32) & 0x7fffffffL);
            int produced = (int)(state & 0xffffffffL);
            if (consumed < 0 || consumed > remaining || produced < 0 || produced > decoded.length)
                throw new IOException("Zstandard decoder returned invalid bounds");
            frameComplete = state < 0;
            inputOffset += consumed;
            if (produced > byteLimit - decodedBytes) throw new IOException("Zstandard decoded byte budget exceeded");
            decodedBytes += produced;
            if (produced != 0) { outputEnd = produced; return true; }
            if (eof && inputOffset == inputEnd && frameComplete) return false;
            if (consumed == 0) {
                if (eof) throw new EOFException("Zstandard frame is truncated");
                if (remaining != 0) throw new IOException("Zstandard decoder made no progress");
            }
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Zstandard decoding interrupted");
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        long owned = handle;
        handle = 0;
        try { if (owned != 0) release(owned); }
        finally { source.close(); }
    }

    private static native long create(int windowLogMax) throws IOException;
    private static native long decode(long handle, byte[] input, int offset, int length, byte[] output) throws IOException;
    private static native void release(long handle);
}
