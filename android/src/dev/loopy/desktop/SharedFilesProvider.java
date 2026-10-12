package dev.loopy.desktop;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Android's document picker and Linux /mnt/shared expose the same app-owned files. */
public final class SharedFilesProvider extends DocumentsProvider {
    private static final String ROOT_ID = "shared";
    private static final String[] ROOT_COLUMNS = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_TITLE, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES};
    private static final String[] FILE_COLUMNS = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};

    @Override public boolean onCreate() { return true; }
    public static File directory(android.content.Context context) {
        File external = context.getExternalFilesDir(null);
        File anchor = external == null ? context.getDataDir() : android.os.Environment.getExternalStorageDirectory();
        java.nio.file.Path base = anchor.toPath().toAbsolutePath().normalize();
        java.nio.file.Path requested = new File(external == null ? context.getFilesDir() : external, "shared")
            .toPath().toAbsolutePath().normalize();
        if (!requested.startsWith(base)) throw new IllegalStateException("Shared directory escaped its framework storage");
        try {
            // Resolve only the OS-supplied storage anchor (for example /data/user/0).
            // Every app-controlled parent and shared itself must remain a real directory.
            java.nio.file.Path candidate = anchor.getCanonicalFile().toPath();
            for (java.nio.file.Path part : base.relativize(requested)) {
                candidate = candidate.resolve(part);
                if (java.nio.file.Files.isSymbolicLink(candidate))
                    throw new IllegalStateException("Shared directory crosses a symlink");
            }
            File result = candidate.toFile();
            if (!result.isDirectory() && !result.mkdirs()) throw new IllegalStateException("Shared directory unavailable");
            if (java.nio.file.Files.isSymbolicLink(candidate)) throw new IllegalStateException("Shared directory is a symlink");
            return result;
        } catch (IOException failure) { throw new IllegalStateException("Shared directory unavailable", failure); }
    }
    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(projection == null ? ROOT_COLUMNS : projection);
        cursor.newRow().add(Root.COLUMN_ROOT_ID, ROOT_ID).add(Root.COLUMN_DOCUMENT_ID, ROOT_ID)
            .add(Root.COLUMN_TITLE, "Loopy 공유 파일")
            .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_MIME_TYPES, "*/*");
        return cursor;
    }
    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection == null ? FILE_COLUMNS : projection);
        include(cursor, file(id));
        return cursor;
    }
    @Override public Cursor queryChildDocuments(String id, String[] projection, String sortOrder) throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(projection == null ? FILE_COLUMNS : projection);
        File[] children = file(id).listFiles();
        if (children != null) {
            java.util.Arrays.sort(children, java.util.Comparator.comparing(File::getName));
            for (File child : children) {
                // Symlinks are not exposed to Android document grants.
                if (!java.nio.file.Files.isSymbolicLink(child.toPath())) include(cursor, child);
            }
        }
        return cursor;
    }
    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        return ParcelFileDescriptor.open(file(id), ParcelFileDescriptor.parseMode(mode));
    }
    @Override public String createDocument(String parent, String mime, String name) throws FileNotFoundException {
        validateName(name);
        File directory = file(parent);
        if (!directory.isDirectory()) throw new FileNotFoundException("Parent is not a directory");
        File created = new File(directory, name);
        if (created.exists() || java.nio.file.Files.isSymbolicLink(created.toPath()))
            throw new FileNotFoundException("A file with that name already exists");
        try {
            boolean done = Document.MIME_TYPE_DIR.equals(mime) ? created.mkdir() : created.createNewFile();
            if (!done) throw new IOException("File creation failed");
            return id(created);
        } catch (IOException | IllegalStateException error) { throw missing(error.getMessage()); }
    }
    @Override public void deleteDocument(String id) throws FileNotFoundException {
        File value = file(id);
        if (ROOT_ID.equals(id) || !value.delete()) throw new FileNotFoundException("Delete failed; directory must be empty");
    }
    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
        validateName(name);
        File value = file(id), target = new File(value.getParentFile(), name);
        if (ROOT_ID.equals(id) || target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())
                || !value.renameTo(target)) throw new FileNotFoundException("Rename failed");
        return id(target);
    }
    @Override public boolean isChildDocument(String parent, String child) {
        try {
            return !parent.equals(child) && file(child).toPath().startsWith(file(parent).toPath());
        } catch (FileNotFoundException error) { return false; }
    }
    private File file(String id) throws FileNotFoundException {
        if (id == null || id.indexOf('\0') >= 0
                || !ROOT_ID.equals(id) && !id.startsWith(ROOT_ID + "/")) throw missing("Invalid document ID");
        try {
            File base = directory(getContext()).getCanonicalFile();
            File candidate = base;
            if (!ROOT_ID.equals(id)) {
                // IDs have one canonical namespace. Empty/legacy IDs must be selected
                // again rather than silently reinterpreted as wider document grants.
                for (String segment : id.substring(ROOT_ID.length() + 1).split("/", -1)) {
                    if (segment.isEmpty() || segment.equals(".") || segment.equals(".."))
                        throw missing("Invalid document ID");
                    candidate = new File(candidate, segment);
                    if (java.nio.file.Files.isSymbolicLink(candidate.toPath())) throw missing("Symlink document unavailable");
                }
            }
            candidate = candidate.getCanonicalFile();
            if (!candidate.toPath().startsWith(base.toPath()) || !candidate.exists()) throw missing("Document unavailable");
            return candidate;
        } catch (IOException | IllegalStateException error) { throw missing(error.getMessage()); }
    }
    private String id(File file) throws FileNotFoundException {
        try {
            java.nio.file.Path base = directory(getContext()).getCanonicalFile().toPath();
            java.nio.file.Path value = file.getCanonicalFile().toPath();
            if (!value.startsWith(base)) throw missing("Document unavailable");
            String relative = base.relativize(value).toString();
            return relative.isEmpty() ? ROOT_ID : ROOT_ID + "/" + relative;
        }
        catch (IOException | IllegalStateException error) { throw missing(error.getMessage()); }
    }
    private void include(MatrixCursor cursor, File value) throws FileNotFoundException {
        String name = value.getName(), mime = Document.MIME_TYPE_DIR;
        if (!value.isDirectory()) {
            int dot = name.lastIndexOf('.');
            mime = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
            if (mime == null) mime = "application/octet-stream";
        }
        int flags = Document.FLAG_SUPPORTS_RENAME | Document.FLAG_SUPPORTS_DELETE;
        if (ROOT_ID.equals(id(value))) flags = 0;
        flags |= value.isDirectory() ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id(value)).add(Document.COLUMN_DISPLAY_NAME, ROOT_ID.equals(id(value)) ? "공유 파일" : name)
            .add(Document.COLUMN_MIME_TYPE, mime).add(Document.COLUMN_FLAGS, flags)
            .add(Document.COLUMN_SIZE, value.length()).add(Document.COLUMN_LAST_MODIFIED, value.lastModified());
    }
    private static void validateName(String name) throws FileNotFoundException {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") || name.contains("/") || name.indexOf('\0') >= 0)
            throw missing("Invalid file name");
    }
    private static FileNotFoundException missing(String text) { return new FileNotFoundException(text); }
}
