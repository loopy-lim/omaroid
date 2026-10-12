package android.content;

import android.content.pm.ApplicationInfo;
import android.content.res.AssetManager;
import java.io.File;

/** Host boundary fixture with real Context getter signatures. */
public final class Context {
    private final File files;
    private final AssetManager assets;
    private final ApplicationInfo info = new ApplicationInfo();
    public Context(File files, AssetManager assets, String apkPath) {
        this.files = files; this.assets = assets; info.sourceDir = apkPath;
    }
    public File getFilesDir() { return files; }
    public AssetManager getAssets() { return assets; }
    public ApplicationInfo getApplicationInfo() { return info; }
}
