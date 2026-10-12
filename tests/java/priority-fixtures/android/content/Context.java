package android.content;

public abstract class Context {
    public static final int MODE_PRIVATE = 0;
    public static final String INPUT_SERVICE = "input";
    public Context getApplicationContext() { return this; }
    public Object getSystemService(String name) { return null; }
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
}
