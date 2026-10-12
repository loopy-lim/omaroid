package dev.loopy.desktop;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Test-only external UID provider of one complete public image, streamed without a second disk copy. */
public final class OmarchyFullDocumentsProvider extends DocumentsProvider {
    static final String TITLE = "Omarchy full image", FILE = "Complete Omarchy ARM64.tar.zst";
    private volatile long bytes;
    private volatile String error = "";
    private final java.util.concurrent.atomic.AtomicInteger opens = new java.util.concurrent.atomic.AtomicInteger();
    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? new String[]{Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_ICON,
            Root.COLUMN_AVAILABLE_BYTES} : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, "public").add(Root.COLUMN_DOCUMENT_ID, "root")
            .add(Root.COLUMN_TITLE, title()).add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_ICON, android.R.drawable.stat_sys_download).add(Root.COLUMN_AVAILABLE_BYTES, 0L);
        return cursor;
    }
    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = documents(projection); add(cursor, id); return cursor;
    }
    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order)
            throws FileNotFoundException {
        if (!"root".equals(parent)) throw new FileNotFoundException("Unknown public directory");
        MatrixCursor cursor = documents(projection); add(cursor, "image"); return cursor;
    }
    private MatrixCursor documents(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? new String[]{Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED} : projection);
        Bundle extras = new Bundle(); extras.putInt("owner_uid", Process.myUid());
        extras.putInt("stream_opens", opens.get()); extras.putLong("stream_bytes", bytes);
        extras.putString("stream_error", error); cursor.setExtras(extras); return cursor;
    }
    private void add(MatrixCursor cursor, String id) throws FileNotFoundException {
        if (!"root".equals(id) && !"image".equals(id)) throw new FileNotFoundException("Unknown public file");
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, "root".equals(id) ? title() : FILE)
            .add(Document.COLUMN_MIME_TYPE, "root".equals(id) ? Document.MIME_TYPE_DIR : "application/zstd")
            .add(Document.COLUMN_SIZE, "root".equals(id) ? null : imageBytes())
            .add(Document.COLUMN_FLAGS, 0).add(Document.COLUMN_LAST_MODIFIED, 0L);
    }
    private String title() {
        String packageName = getContext().getPackageName().replaceFirst("\\.documents$", "");
        return TITLE + " " + packageName.substring(packageName.lastIndexOf('.') + 1);
    }
    private long imageBytes() throws FileNotFoundException {
        try (InputStream source = getContext().getAssets().open("omarchy-runtime.properties")) {
            byte[] bytes = source.readNBytes(4097);
            if (bytes.length == 0 || bytes.length > 4096) throw new java.io.IOException("Catalog byte budget");
            java.util.Properties catalog = new java.util.Properties();
            catalog.load(new java.io.ByteArrayInputStream(bytes));
            long size = Long.parseLong(catalog.getProperty("archive_bytes"));
            if (size <= 0 || size > 4L * 1024 * 1024 * 1024) throw new java.io.IOException("Archive byte budget");
            return size;
        } catch (Exception invalid) { throw new FileNotFoundException("Pinned public image size unavailable"); }
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal cancel)
            throws FileNotFoundException {
        if (!"image".equals(id) || !"r".equals(mode) || opens.incrementAndGet() != 1)
            throw new FileNotFoundException("Single read of owned public image required");
        try {
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
            new Thread(() -> stream(pipe[1], cancel), "owned-complete-image-stream").start();
            return pipe[0];
        } catch (java.io.IOException failed) { throw new FileNotFoundException("Public pipe unavailable"); }
    }
    private void stream(ParcelFileDescriptor writer, CancellationSignal cancel) {
        HttpURLConnection connection = null;
        try (OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(writer);
                InputStream endpoint = getContext().getAssets().open("public-endpoint.txt")) {
            byte[] value = new byte[256]; int count = endpoint.read(value);
            String address = new String(value, 0, count, StandardCharsets.UTF_8).trim();
            if (!address.matches("http://127\\.0\\.0\\.1:[0-9]{4,5}/omarchy-full-image"))
                throw new java.io.IOException("Owned loopback endpoint required");
            connection = (HttpURLConnection)new URL(address).openConnection();
            connection.setConnectTimeout(10000); connection.setReadTimeout(120000);
            connection.setInstanceFollowRedirects(false);
            long expectedBytes = imageBytes();
            if (connection.getResponseCode() != 200 || connection.getContentLengthLong() != expectedBytes)
                throw new java.io.IOException("Complete pinned image length unavailable");
            try (InputStream source = connection.getInputStream()) {
                byte[] block = new byte[262144];
                while ((count = source.read(block)) != -1) {
                    if (cancel != null) cancel.throwIfCanceled();
                    output.write(block, 0, count); bytes += count;
                }
            }
            if (bytes != expectedBytes) throw new java.io.IOException("Incomplete public image stream");
        } catch (Exception failure) {
            error = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            try { writer.closeWithError(error); } catch (java.io.IOException closed) { /* Native reader owns failure. */ }
        } finally { if (connection != null) connection.disconnect(); }
    }
}
