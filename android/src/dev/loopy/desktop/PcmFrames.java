package dev.loopy.desktop;

/** Preserve four-byte S16LE stereo frames across FIFO read boundaries. */
final class PcmFrames {
    interface Consumer { void write(byte[] bytes, int count) throws Exception; }
    private final byte[] buffer = new byte[8196];
    private int pending;

    void accept(byte[] bytes, int count, Consumer consumer) throws Exception {
        if (count < 0 || count > 8192 || count > bytes.length) throw new IllegalArgumentException("PCM block size");
        System.arraycopy(bytes, 0, buffer, pending, count);
        int total = pending + count, complete = total & ~3;
        if (complete != 0) consumer.write(buffer, complete);
        pending = total - complete;
        System.arraycopy(buffer, complete, buffer, 0, pending);
    }

    static boolean nonzero(byte[] bytes, int count) {
        for (int i = 0; i < count; i++) if (bytes[i] != 0) return true;
        return false;
    }
}
