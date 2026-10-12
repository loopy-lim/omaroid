package dev.loopy.desktop;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.LongSupplier;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/** Lossless zlib only; decoded allocations remain bounded by validated frame metadata. */
public final class AndroidInsideFrameCodec {
    /** A null result means retain the original FRAME, never a malformed compressed payload. */
    public static byte[] deflate(byte[] raw) {
        return deflate(raw, System::nanoTime);
    }
    /** Bound work between native calls; a single native call is not preempted by this clock. */
    static byte[] deflate(byte[] raw, LongSupplier clock) {
        AndroidInsideProtocol.require(raw != null && raw.length > 0
            && raw.length <= AndroidInsideProtocol.MAX_FRAME_BYTES && clock != null, "inside-frame-codec-input");
        if (raw.length < 4096) return null;
        long started = clock.getAsLong();
        Deflater codec = new Deflater(Deflater.BEST_SPEED);
        try {
            byte[] packed = new byte[raw.length]; int used = 0, consumed = 0;
            while (consumed < raw.length) {
                if (expired(started, clock.getAsLong())) return null;
                int chunk = Math.min(65536, raw.length - consumed);
                codec.setInput(raw, consumed, chunk); consumed += chunk;
                while (!codec.needsInput()) {
                    if (expired(started, clock.getAsLong()) || used == packed.length) return null;
                    int count = codec.deflate(packed, used, Math.min(16384, packed.length - used));
                    used += count;
                    if (count == 0 && !codec.needsInput()) return null;
                }
            }
            codec.finish();
            while (!codec.finished() && used < packed.length) {
                if (expired(started, clock.getAsLong())) return null;
                int count = codec.deflate(packed, used, Math.min(16384, packed.length - used));
                if (count == 0) return null;
                used += count;
            }
            return !expired(started, clock.getAsLong()) && codec.finished() && used + 8L < raw.length
                ? Arrays.copyOf(packed, used) : null;
        } finally { codec.end(); }
    }
    private static boolean expired(long started, long now) {
        long elapsed = now - started;
        return elapsed < 0 || elapsed >= 25_000_000L;
    }
    /** Exactly one complete wrapped stream, with no dictionary, surplus output or trailing input. */
    public static byte[] inflate(byte[] packed, int expected) throws IOException {
        if (packed == null || packed.length == 0 || packed.length > AndroidInsideProtocol.MAX_FRAME_BYTES
                || expected <= 0 || expected > AndroidInsideProtocol.MAX_FRAME_BYTES)
            throw new IOException("inside-frame-codec-size");
        Inflater codec = new Inflater();
        try {
            codec.setInput(packed); byte[] raw = new byte[expected]; int used = 0;
            while (!codec.finished()) {
                // Reuse the existing array for the overflow probe; rejected output is never returned.
                int count = used < expected ? codec.inflate(raw, used, expected - used) : codec.inflate(raw, 0, 1);
                if (used == expected && count != 0) throw new IOException("inside-frame-codec-output");
                used += count;
                if (!codec.finished() && count == 0) {
                    if (codec.needsDictionary()) throw new IOException("inside-frame-codec-dictionary");
                    if (codec.needsInput()) throw new IOException("inside-frame-codec-truncated");
                    throw new IOException("inside-frame-codec-stalled");
                }
            }
            if (used != expected || codec.getRemaining() != 0) throw new IOException("inside-frame-codec-length");
            return raw;
        } catch (DataFormatException invalid) {
            throw new IOException("inside-frame-codec-data", invalid);
        } finally { codec.end(); }
    }
    private AndroidInsideFrameCodec() { }
}
