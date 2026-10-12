package dev.loopy.desktop;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

/** Private, public-data pipe provider for the isolated validation APK only. */
public final class OmarchyFixtureProvider extends ContentProvider {
    static final AtomicInteger writers = new AtomicInteger();
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String kind = uri.getLastPathSegment();
        if (!"r".equals(mode) || !("valid".equals(kind) || "bad".equals(kind) || "slow".equals(kind)))
            throw new FileNotFoundException("Unknown owned public fixture");
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            writers.incrementAndGet();
            Thread writer = new Thread(() -> {
                try (InputStream source = getContext().getAssets().open("fixture.tar.zst");
                        OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    byte[] bytes = new byte[16]; int count; boolean first = true;
                    while ((count = source.read(bytes)) != -1) {
                        if (first && "bad".equals(kind)) bytes[0] ^= 1;
                        first = false; output.write(bytes, 0, count); output.flush();
                        Thread.sleep("slow".equals(kind) ? 1000 : 100);
                    }
                } catch (Exception expectedReaderCancellation) {
                    // This is an owned fixture pipe; no URI or user data is logged.
                } finally { writers.decrementAndGet(); }
            }, "omarchy-public-fixture");
            writer.setDaemon(true); writer.start(); return pipe[0];
        } catch (java.io.IOException unavailable) { throw new FileNotFoundException("Fixture pipe unavailable"); }
    }
    @Override public String getType(Uri uri) { return "application/zstd"; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
}
