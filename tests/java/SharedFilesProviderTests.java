package dev.loopy.desktop;

import android.content.Context;
import android.database.Cursor;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import java.io.FileNotFoundException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

/** Real provider callbacks and file IO; framework URI dispatch is covered on Android. */
public final class SharedFilesProviderTests {
    private interface Operation { void run() throws Exception; }
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static void rejected(Operation action) throws Exception {
        try { action.run(); throw new AssertionError("invalid document operation succeeded"); }
        catch (FileNotFoundException expected) { }
    }
    private static String field(Cursor cursor, String name) {
        require(cursor.moveToFirst(), "document query was empty");
        return cursor.getString(cursor.getColumnIndexOrThrow(name));
    }
    public static void main(String[] args) throws Exception {
        Path temporary = Files.createTempDirectory("loopy-shared-contract-");
        Context context = new Context(temporary.toFile());
        SharedFilesProvider provider = new SharedFilesProvider(); provider.attach(context); provider.onCreate();
        Path root = SharedFilesProvider.directory(context).toPath();
        try {
            switch (args[0]) {
                case "root": root(provider); break;
                case "files": files(provider, root); break;
                case "invalid": invalid(provider, temporary, root); break;
                case "symlinks": symlinks(provider, temporary, root); break;
                case "root-protection": rootProtection(provider, root); break;
                case "children": children(provider, root); break;
                case "root-symlink": rootSymlink(provider, temporary, root); break;
                case "parent-symlink": parentSymlink(temporary); break;
                case "framework-alias": frameworkAlias(temporary); break;
                default: throw new AssertionError("unknown test");
            }
            System.out.println("PASS shared documents: " + args[0]);
        } finally {
            try (java.util.stream.Stream<Path> files = Files.walk(temporary)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception failure) { throw new RuntimeException(failure); }
                });
            }
        }
    }
    private static void root(SharedFilesProvider provider) throws Exception {
        try (Cursor roots = provider.queryRoots(null)) {
            String id = field(roots, Root.COLUMN_DOCUMENT_ID);
            require("shared".equals(id), "provider root must use nonempty stable document ID");
            // DocumentsContract requires a second nonempty URI path segment.
            URI uri = new URI("content", "dev.loopy.desktop.shared", "/document/" + id, null);
            require(uri.getPath().split("/").length == 3, "root ID produces an invalid document URI");
            try (Cursor document = provider.queryDocument(id, null)) {
                require("shared".equals(field(document, Document.COLUMN_DOCUMENT_ID)), "root document ID changed");
            }
        }
    }
    private static void files(SharedFilesProvider provider, Path root) throws Exception {
        String folder = provider.createDocument("shared", Document.MIME_TYPE_DIR, "한글 shared");
        require("shared/한글 shared".equals(folder), "directory ID escaped namespace");
        String id = provider.createDocument(folder, "text/plain", "note.txt");
        require("shared/한글 shared/note.txt".equals(id), "file ID escaped namespace");
        byte[] payload = "Linux ↔ Android 한글".getBytes(StandardCharsets.UTF_8);
        try (ParcelFileDescriptor descriptor = provider.openDocument(id, "rw", null)) { descriptor.file.write(payload); }
        require(java.util.Arrays.equals(payload, Files.readAllBytes(root.resolve("한글 shared/note.txt"))), "provider wrote a different shared file");
        String renamed = provider.renameDocument(id, "renamed.txt");
        require("shared/한글 shared/renamed.txt".equals(renamed), "rename returned invalid document ID");
        require(!Files.exists(root.resolve("한글 shared/note.txt")), "rename kept the old file");
        require(Files.readString(root.resolve("한글 shared/renamed.txt")).equals("Linux ↔ Android 한글"), "rename lost payload");
        rejected(() -> provider.deleteDocument(folder));
        provider.deleteDocument(renamed); provider.deleteDocument(folder);
        require(!Files.exists(root.resolve("한글 shared")), "provider deletion did not reach shared filesystem");
    }
    private static void invalid(SharedFilesProvider provider, Path temporary, Path root) throws Exception {
        Files.writeString(temporary.resolve("secret.txt"), "outside");
        Files.writeString(root.resolve("inside.txt"), "inside");
        String[] invalid = {"", "inside.txt", "/shared", "../secret.txt", "shared/", "shared//inside.txt",
            "shared/./inside.txt", "shared/../secret.txt", "shared/nested/../../secret.txt", "shared/inside.txt/", "shared/\0bad"};
        for (String id : invalid) {
            rejected(() -> provider.queryDocument(id, null));
            rejected(() -> provider.openDocument(id, "r", null));
        }
        rejected(() -> provider.createDocument("shared", "text/plain", "../secret.txt"));
        rejected(() -> provider.renameDocument("shared/inside.txt", "../secret.txt"));
        require(Files.readString(temporary.resolve("secret.txt")).equals("outside"), "outside sentinel changed");
        require(Files.readString(root.resolve("inside.txt")).equals("inside"), "invalid operation changed a shared file");
    }
    private static void symlinks(SharedFilesProvider provider, Path temporary, Path root) throws Exception {
        Files.writeString(root.resolve("plain.txt"), "inside");
        Files.writeString(temporary.resolve("secret.txt"), "outside");
        Files.createSymbolicLink(root.resolve("inside-link"), root.resolve("plain.txt"));
        Files.createSymbolicLink(root.resolve("outside-link"), temporary.resolve("secret.txt"));
        Files.createSymbolicLink(root.resolve("outside-dir"), temporary);
        for (String id : new String[]{"shared/inside-link", "shared/outside-link", "shared/outside-dir/secret.txt"}) {
            rejected(() -> provider.queryDocument(id, null));
            rejected(() -> provider.openDocument(id, "r", null));
        }
        try (Cursor children = provider.queryChildDocuments("shared", null, null)) {
            require(children.getCount() == 1, "symlink appeared in document listing");
            require("shared/plain.txt".equals(field(children, Document.COLUMN_DOCUMENT_ID)), "plain document ID changed");
        }
    }
    private static void rootProtection(SharedFilesProvider provider, Path root) throws Exception {
        rejected(() -> provider.renameDocument("shared", "other"));
        rejected(() -> provider.deleteDocument("shared"));
        require(Files.isDirectory(root), "provider root disappeared");
        try (Cursor document = provider.queryDocument("shared", null)) {
            require(document.moveToFirst(), "root unavailable");
            int flags = document.getInt(document.getColumnIndexOrThrow(Document.COLUMN_FLAGS));
            require((flags & (Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME)) == 0, "root exposes destructive flags");
            require((flags & Document.FLAG_DIR_SUPPORTS_CREATE) != 0, "root creation was disabled");
        }
    }
    private static void children(SharedFilesProvider provider, Path root) throws Exception {
        Files.createDirectories(root.resolve("shared/sub"));
        Files.writeString(root.resolve("shared/sub/one.txt"), "one");
        Files.createDirectory(root.resolve("shared-sibling"));
        Files.writeString(root.resolve("two.txt"), "two");
        Set<String> actual = new HashSet<>();
        try (Cursor cursor = provider.queryChildDocuments("shared", null, null)) {
            while (cursor.moveToNext()) actual.add(cursor.getString(cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)));
        }
        require(actual.equals(Set.of("shared/shared", "shared/shared-sibling", "shared/two.txt")), "root and same-name folder IDs collide");
        require(provider.isChildDocument("shared", "shared/shared/sub/one.txt"), "root ancestry missing");
        require(provider.isChildDocument("shared/shared", "shared/shared/sub/one.txt"), "nested ancestry missing");
        require(!provider.isChildDocument("shared/shared", "shared/shared-sibling"), "sibling prefix leaked into ancestry");
        require(!provider.isChildDocument("shared", "shared"), "root is its own child");
        require(!provider.isChildDocument("shared", "two.txt"), "legacy child bypassed namespace");
    }
    private static void rootSymlink(SharedFilesProvider provider, Path temporary, Path root) throws Exception {
        Path privateDirectory = Files.createDirectory(temporary.resolve("private"));
        Files.writeString(privateDirectory.resolve("secret.txt"), "private sentinel");
        Files.delete(root); Files.createSymbolicLink(root, privateDirectory);
        rejected(() -> provider.queryDocument("shared", null));
        rejected(() -> provider.openDocument("shared/secret.txt", "r", null));
        rejected(() -> provider.createDocument("shared", "text/plain", "exposed.txt"));
        require(!Files.exists(privateDirectory.resolve("exposed.txt")), "root grant created private data");
    }
    private static void parentSymlink(Path temporary) throws Exception {
        Path privateDirectory = Files.createDirectories(temporary.resolve("private/files/shared"));
        Files.writeString(privateDirectory.resolve("secret.txt"), "private sentinel");
        Files.createSymbolicLink(temporary.resolve("alias"), temporary.resolve("private"));
        Context context = new Context(temporary.resolve("alias/files").toFile(), temporary.toFile());
        SharedFilesProvider provider = new SharedFilesProvider(); provider.attach(context); provider.onCreate();
        rejected(() -> provider.queryDocument("shared", null));
        rejected(() -> provider.openDocument("shared/secret.txt", "r", null));
        rejected(() -> provider.createDocument("shared", "text/plain", "exposed.txt"));
        require(!Files.exists(privateDirectory.resolve("exposed.txt")), "parent grant created private data");
    }
    private static void frameworkAlias(Path temporary) throws Exception {
        Path volume = Files.createDirectories(temporary.resolve("volume/files"));
        Path alias = temporary.resolve("framework-storage");
        Files.createSymbolicLink(alias, volume.getParent());
        for (boolean internal : new boolean[]{false, true}) {
            Context context = new Context(alias.resolve("files").toFile(), alias.toFile()); context.internal = internal;
            SharedFilesProvider provider = new SharedFilesProvider(); provider.attach(context); provider.onCreate();
            String name = internal ? "internal.txt" : "external.txt";
            String id = provider.createDocument("shared", "text/plain", name);
            require(id.equals("shared/" + name) && Files.isRegularFile(volume.resolve("shared").resolve(name)),
                "trusted framework storage alias broke normal shared files");
        }
    }
}
