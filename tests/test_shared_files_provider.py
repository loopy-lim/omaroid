"""Exercise production provider IDs and filesystem operations on real host files.

Android framework callbacks use lightweight boundary fixtures here; instrumentation
separately covers actual DocumentsContract and ContentResolver dispatch.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
STUBS = {
    "android/content/Context.java": """package android.content;
import java.io.File;
public class Context {
 private final File directory,anchor;
 public boolean internal;
 public Context(File directory) { this(directory,directory); }
 public Context(File directory,File anchor) { this.directory=directory;this.anchor=anchor;android.os.Environment.storageRoot=anchor; }
 public File getExternalFilesDir(String kind) { return internal?null:directory; }
 public File getFilesDir() { return directory; }
 public File getDataDir() { return anchor; }
} """,
    "android/database/Cursor.java": """package android.database;
public interface Cursor extends AutoCloseable {
 boolean moveToFirst(); boolean moveToNext(); int getCount();
 int getColumnIndexOrThrow(String name); String getString(int column); int getInt(int column);
 void close();
} """,
    "android/database/MatrixCursor.java": """package android.database;
import java.util.ArrayList;
import java.util.List;
public class MatrixCursor implements Cursor {
 private final String[] columns; private final List<Object[]> rows=new ArrayList<>(); private int position=-1;
 public MatrixCursor(String[] columns) { this.columns=columns; }
 public RowBuilder newRow() { Object[] row=new Object[columns.length]; rows.add(row); return new RowBuilder(row); }
 public final class RowBuilder {
  private final Object[] row; private RowBuilder(Object[] row) { this.row=row; }
  public RowBuilder add(String key,Object value) {
   for(int i=0;i<columns.length;i++) if(columns[i].equals(key)) row[i]=value;
   return this;
  }
 }
 public boolean moveToFirst() { position=0; return !rows.isEmpty(); }
 public boolean moveToNext() { return ++position<rows.size(); }
 public int getCount() { return rows.size(); }
 public int getColumnIndexOrThrow(String key) {
  for(int i=0;i<columns.length;i++) if(columns[i].equals(key)) return i;
  throw new IllegalArgumentException(key);
 }
 public String getString(int column) { return String.valueOf(rows.get(position)[column]); }
 public int getInt(int column) { return ((Number)rows.get(position)[column]).intValue(); }
 public void close() { }
} """,
    "android/os/CancellationSignal.java": "package android.os; public final class CancellationSignal { }",
    "android/os/Environment.java": """package android.os;
import java.io.File;
public final class Environment { public static File storageRoot; public static File getExternalStorageDirectory() { return storageRoot; } }
""",
    "android/os/ParcelFileDescriptor.java": """package android.os;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
public final class ParcelFileDescriptor implements AutoCloseable {
 public final RandomAccessFile file;
 private ParcelFileDescriptor(File path,int mode) throws FileNotFoundException { file=new RandomAccessFile(path,mode==0?"r":"rw"); }
 public static int parseMode(String mode) { return "r".equals(mode)?0:1; }
 public static ParcelFileDescriptor open(File path,int mode) throws FileNotFoundException { return new ParcelFileDescriptor(path,mode); }
 public void close() throws IOException { file.close(); }
} """,
    "android/provider/DocumentsContract.java": """package android.provider;
public final class DocumentsContract {
 public static final class Root {
  public static final String COLUMN_ROOT_ID="root_id",COLUMN_DOCUMENT_ID="document_id",COLUMN_TITLE="title",COLUMN_FLAGS="flags",COLUMN_MIME_TYPES="mime_types";
  public static final int FLAG_SUPPORTS_CREATE=1,FLAG_LOCAL_ONLY=2;
 }
 public static final class Document {
  public static final String COLUMN_DOCUMENT_ID="document_id",COLUMN_DISPLAY_NAME="display_name",COLUMN_MIME_TYPE="mime_type",COLUMN_FLAGS="flags",COLUMN_SIZE="size",COLUMN_LAST_MODIFIED="last_modified",MIME_TYPE_DIR="vnd.android.document/directory";
  public static final int FLAG_SUPPORTS_RENAME=1,FLAG_SUPPORTS_DELETE=2,FLAG_DIR_SUPPORTS_CREATE=4,FLAG_SUPPORTS_WRITE=8;
 }
} """,
    "android/provider/DocumentsProvider.java": """package android.provider;
import android.content.Context;
import android.database.Cursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import java.io.FileNotFoundException;
public abstract class DocumentsProvider {
 private Context context;
 public void attach(Context value) { context=value; }
 public Context getContext() { return context; }
 public abstract boolean onCreate();
 public abstract Cursor queryRoots(String[] projection);
 public abstract Cursor queryDocument(String id,String[] projection) throws FileNotFoundException;
 public abstract Cursor queryChildDocuments(String id,String[] projection,String order) throws FileNotFoundException;
 public abstract ParcelFileDescriptor openDocument(String id,String mode,CancellationSignal signal) throws FileNotFoundException;
 public abstract String createDocument(String parent,String mime,String name) throws FileNotFoundException;
 public abstract void deleteDocument(String id) throws FileNotFoundException;
 public abstract String renameDocument(String id,String name) throws FileNotFoundException;
 public abstract boolean isChildDocument(String parent,String child);
} """,
    "android/webkit/MimeTypeMap.java": """package android.webkit;
public final class MimeTypeMap {
 public static MimeTypeMap getSingleton() { return new MimeTypeMap(); }
 public String getMimeTypeFromExtension(String extension) { return "txt".equals(extension)?"text/plain":null; }
} """,
}


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class SharedFilesProviderTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-doc-provider-")
        cls.addClassCleanup(cls.temporary.cleanup)
        folder = Path(cls.temporary.name)
        sources = []
        for relative, content in STUBS.items():
            path = folder / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
            sources.append(path)
        sources += [ROOT / "android/src/dev/loopy/desktop/SharedFilesProvider.java",
                    ROOT / "tests/java/SharedFilesProviderTests.java"]
        cls.classes = folder / "classes"
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.classes),
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, name):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.classes),
                                 "dev.loopy.desktop.SharedFilesProviderTests", name],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("PASS shared documents: " + name, result.stdout)

    def test_root_id_can_roundtrip_through_document_uri(self):
        self.run_case("root")

    def test_create_write_rename_delete_preserves_same_shared_files(self):
        self.run_case("files")

    def test_invalid_and_legacy_ids_cannot_escape_namespace(self):
        self.run_case("invalid")

    def test_direct_symlink_documents_cannot_expose_hidden_targets(self):
        self.run_case("symlinks")

    def test_provider_root_cannot_be_renamed_or_deleted(self):
        self.run_case("root-protection")

    def test_children_and_ancestry_use_unique_namespaced_ids(self):
        self.run_case("children")

    def test_shared_root_symlink_cannot_reinterpret_root_grants(self):
        self.run_case("root-symlink")

    def test_shared_parent_symlink_cannot_expose_private_files(self):
        self.run_case("parent-symlink")

    def test_os_supplied_storage_alias_keeps_external_and_internal_paths_usable(self):
        self.run_case("framework-alias")


if __name__ == "__main__":
    unittest.main()
