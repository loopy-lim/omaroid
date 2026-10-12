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

/** External UID, public-data-only DocumentsProvider; never shipped in production. */
public final class OmarchyDocumentsFixture extends DocumentsProvider {
    static final String TITLE = "Omarchy public fixture", FILE = "Public installer test.tar.zst";
    private final java.util.concurrent.atomic.AtomicInteger streamOpens = new java.util.concurrent.atomic.AtomicInteger();
    @Override public boolean onCreate() { return true; }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? new String[] {
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_FLAGS,
            Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES} : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, "public").add(Root.COLUMN_DOCUMENT_ID, "root")
            .add(Root.COLUMN_TITLE, title()).add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_ICON, android.R.drawable.stat_sys_download).add(Root.COLUMN_AVAILABLE_BYTES, 0L);
        return cursor;
    }
    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = documents(projection); add(cursor, id); return cursor;
    }
    @Override public Cursor queryChildDocuments(String parent, String[] projection, String order) throws FileNotFoundException {
        if (!"root".equals(parent)) throw new FileNotFoundException("Unknown fixture directory");
        MatrixCursor cursor = documents(projection); add(cursor, "image"); return cursor;
    }
    private MatrixCursor documents(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? new String[] {
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED} : projection);
        Bundle extras = new Bundle(); extras.putInt("owner_uid", Process.myUid());
        extras.putInt("stream_opens", streamOpens.get()); cursor.setExtras(extras);
        return cursor;
    }
    private void add(MatrixCursor cursor, String id) throws FileNotFoundException {
        if (!("root".equals(id) || "image".equals(id))) throw new FileNotFoundException("Unknown fixture document");
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, "root".equals(id) ? title() : FILE)
            .add(Document.COLUMN_MIME_TYPE, "root".equals(id) ? Document.MIME_TYPE_DIR : "application/zstd")
            .add(Document.COLUMN_SIZE, "root".equals(id) ? null : 0L).add(Document.COLUMN_FLAGS, 0)
            .add(Document.COLUMN_LAST_MODIFIED, 0L);
    }
    private String title() {
        String name = getContext().getPackageName();
        return TITLE + " " + name.substring(name.lastIndexOf('.') + 1);
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal cancel)
            throws FileNotFoundException {
        if (!"image".equals(id) || !"r".equals(mode)) throw new FileNotFoundException("Read-only public image");
        streamOpens.incrementAndGet();
        try {
            boolean held = holdFirst();
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            Thread worker = new Thread(() -> {
                try (InputStream source = getContext().getAssets().open("fixture.tar.zst");
                        OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    byte[] block = new byte[16]; int count;
                    while ((count = source.read(block)) != -1) {
                        output.write(block, 0, count); output.flush();
                        if (held) { waitForReaderClose(pipe[1]); return; }
                        Thread.sleep(300);
                    }
                } catch (Exception readerClosed) { /* Only the owned public fixture is streamed. */ }
            }, "owned-documents-fixture");
            worker.setDaemon(true); worker.start(); return pipe[0];
        } catch (java.io.IOException failed) { throw new FileNotFoundException("Fixture pipe unavailable"); }
    }
    private boolean holdFirst() throws java.io.IOException {
        try (InputStream mode = getContext().getAssets().open("grant-mode.txt")) {
            byte[] bytes = new byte[32]; int count = mode.read(bytes);
            return new String(bytes, 0, count, java.nio.charset.StandardCharsets.UTF_8).trim().startsWith("interrupted")
                && new java.io.File(getContext().getFilesDir(), "public-first-open").createNewFile();
        }
    }
    private void waitForReaderClose(ParcelFileDescriptor writer) throws Exception {
        android.system.StructPollfd poll = new android.system.StructPollfd();
        poll.fd = writer.getFileDescriptor(); poll.events = 0;
        long end = android.os.SystemClock.elapsedRealtime() + 30000;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            android.system.Os.poll(new android.system.StructPollfd[]{poll}, 50);
            if ((poll.revents & (android.system.OsConstants.POLLERR | android.system.OsConstants.POLLHUP
                    | android.system.OsConstants.POLLNVAL)) != 0) return;
        }
        throw new java.io.IOException("Owned process termination was not observed");
    }
}
