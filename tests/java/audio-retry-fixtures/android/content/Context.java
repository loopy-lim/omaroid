package android.content;

/** Native Android boundaries only; the production launcher/player run unchanged. */
public class Context {
    private final java.io.File files;
    public static volatile int permissionChecks;
    public Context(java.io.File files) { this.files = files; }
    public Context getApplicationContext() { return this; }
    public java.io.File getFilesDir() { return files; }
    public <T> T getSystemService(Class<T> type) { return type.cast(android.media.AudioManager.INSTANCE); }
    public int checkSelfPermission(String permission) { permissionChecks++; return -1; }
}
