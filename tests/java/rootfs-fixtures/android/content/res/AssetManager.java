package android.content.res;

import java.io.IOException;
import java.io.InputStream;

/** Counts actual reads and injects one partial-read/close failure at the asset boundary. */
public final class AssetManager {
    private final byte[] bytes;
    public int opens, bytesRead;
    public boolean failNextRead, failNextClose;
    public AssetManager(byte[] bytes) { this.bytes = bytes.clone(); }
    public InputStream open(String name) throws IOException {
        if (!name.equals("rootfs.tar.gz")) throw new IOException("unknown fixture asset");
        opens++;
        boolean failRead = failNextRead, failClose = failNextClose;
        failNextRead = false; failNextClose = false;
        return new InputStream() {
            private int position;
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) == -1 ? -1 : one[0] & 255;
            }
            @Override public int read(byte[] output, int offset, int length) throws IOException {
                if (length == 0) return 0;
                if (failRead && position >= 20) throw new IOException("injected partial asset read");
                if (position == bytes.length) return -1;
                int count = Math.min(length, bytes.length - position);
                if (failRead) count = Math.min(count, 20 - position);
                System.arraycopy(bytes, position, output, offset, count);
                position += count; bytesRead += count;
                return count;
            }
            @Override public void close() throws IOException {
                if (failClose) throw new IOException("injected asset close failure");
            }
        };
    }
}
