package dev.loopy.desktop;

import android.app.Instrumentation;
import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** Actual Android provider dispatch, independent of Linux display startup. */
final class SharedFilesTests {
    private static final String AUTHORITY = "dev.loopy.desktop.shared";
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    SharedFilesTests(Instrumentation runner) { this.runner = runner; }

    void sharedFilesRoundTripThroughContentResolver() throws Exception {
        ContentResolver resolver = runner.getTargetContext().getContentResolver();
        String rootId = null;
        try (Cursor roots = resolver.query(DocumentsContract.buildRootsUri(AUTHORITY), null, null, null, null)) {
            require(roots != null && roots.moveToFirst(), "shared provider root is unavailable");
            rootId = roots.getString(roots.getColumnIndexOrThrow(Root.COLUMN_DOCUMENT_ID));
        }
        require("shared".equals(rootId), "shared provider root document ID is not canonical");
        Uri rootUri = DocumentsContract.buildDocumentUri(AUTHORITY, rootId);
        require(rootId.equals(DocumentsContract.getDocumentId(rootUri)), "root document URI cannot roundtrip");
        try (Cursor root = resolver.query(rootUri, null, null, null, null)) {
            require(root != null && root.moveToFirst(), "ContentResolver cannot query shared root");
            int flags = root.getInt(root.getColumnIndexOrThrow(Document.COLUMN_FLAGS));
            require((flags & Document.FLAG_DIR_SUPPORTS_CREATE) != 0, "shared root cannot create documents");
            require((flags & (Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME)) == 0,
                "shared root advertises destructive operations");
        }
        String name = "loopy-saf-" + UUID.randomUUID();
        Path directory = SharedFilesProvider.directory(runner.getTargetContext()).toPath().resolve(name);
        byte[] expected = "Android ↔ Linux shared 한글 % + #".getBytes(StandardCharsets.UTF_8);
        Uri folder = null, file = null;
        try {
            folder = DocumentsContract.createDocument(resolver, rootUri, Document.MIME_TYPE_DIR, name);
            require(folder != null && ("shared/" + name).equals(DocumentsContract.getDocumentId(folder)),
                "ContentResolver create returned an invalid folder ID");
            file = DocumentsContract.createDocument(resolver, folder, "text/plain", "한글 %+#.txt");
            require(file != null && ("shared/" + name + "/한글 %+#.txt").equals(DocumentsContract.getDocumentId(file)),
                "Unicode document URI cannot roundtrip");
            try (OutputStream output = resolver.openOutputStream(file, "wt")) {
                require(output != null, "provider output stream is missing"); output.write(expected);
            }
            require(java.util.Arrays.equals(expected, Files.readAllBytes(directory.resolve("한글 %+#.txt"))),
                "provider write did not reach the filesystem bound to Linux /mnt/shared");
            try (InputStream input = resolver.openInputStream(file)) {
                require(input != null && java.util.Arrays.equals(expected, input.readAllBytes()), "provider read lost Unicode payload");
            }
            file = DocumentsContract.renameDocument(resolver, file, "renamed.txt");
            require(file != null && ("shared/" + name + "/renamed.txt").equals(DocumentsContract.getDocumentId(file)),
                "provider rename returned an invalid document URI");
            require(java.util.Arrays.equals(expected, Files.readAllBytes(directory.resolve("renamed.txt"))), "provider rename lost payload");
            boolean childSeen = false;
            Uri children = DocumentsContract.buildChildDocumentsUri(AUTHORITY, "shared/" + name);
            try (Cursor cursor = resolver.query(children, null, null, null, null)) {
                require(cursor != null, "provider child query failed");
                while (cursor.moveToNext()) {
                    if (("shared/" + name + "/renamed.txt").equals(cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID))))
                        childSeen = true;
                }
            }
            require(childSeen, "renamed document missing from Android child listing");
            require(DocumentsContract.deleteDocument(resolver, file), "provider file deletion failed"); file = null;
            require(DocumentsContract.deleteDocument(resolver, folder), "provider folder deletion failed"); folder = null;
            require(!Files.exists(directory), "provider deletion left the shared fixture behind");
            evidence.put("root_uri", rootUri.toString());
            evidence.put("root_document_id", rootId);
            evidence.put("unicode_payload", new String(expected, StandardCharsets.UTF_8));
            evidence.put("content_resolver_crud", true);
            evidence.put("shared_filesystem_equality", true);
            evidence.put("fixture_cleanup_confirmed", true);
            evidence.put("android_uid", android.os.Process.myUid());
        } finally {
            // Only this UUID fixture is owned by the test; preserve all user shared files.
            if (file != null) try { DocumentsContract.deleteDocument(resolver, file); } catch (Exception ignored) { }
            if (folder != null) try { DocumentsContract.deleteDocument(resolver, folder); } catch (Exception ignored) { }
            if (Files.exists(directory)) try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception failure) { throw new RuntimeException(failure); }
                });
            }
        }
    }

    void sharedFilesRejectsInvalidDocumentRoutes() throws Exception {
        ContentResolver resolver = runner.getTargetContext().getContentResolver();
        String[] invalid = {"", "unscoped.txt", "shared/../outside.txt", "shared//", "shared/./"};
        int rejected = 0;
        for (String id : invalid) {
            Uri uri = DocumentsContract.buildDocumentUri(AUTHORITY, id);
            try (Cursor result = resolver.query(uri, null, null, null, null)) {
                require(result == null || result.getCount() == 0, "invalid document URI exposed data: " + id);
                rejected++;
            } catch (IllegalArgumentException | UnsupportedOperationException expected) { rejected++; }
        }
        require(rejected == invalid.length, "not all invalid document routes were rejected");
        evidence.put("invalid_routes_rejected", rejected);
        evidence.put("legacy_unscoped_uris_require_reselection", true);
    }
}
