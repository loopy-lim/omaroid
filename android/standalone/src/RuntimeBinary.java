package org.omaroid.surface;

import java.io.File;
import java.util.Map;

final class RuntimeBinary {
    static boolean usePocketRoot(File base, String lib) {
        return new File(lib, "libpocketroot.so").canExecute()
                && (base == null || !new File(base, "use-proot").exists());
    }

    static String path(File base, String lib) {
        return lib + (usePocketRoot(base, lib) ? "/libpocketroot.so" : "/libproot.so");
    }

    static void configureEnvironment(Map<String, String> env, File base, String lib, File trace, boolean exitKill) {
        if (usePocketRoot(base, lib)) return;
        env.put("PROOT_LOADER", lib + "/libloader.so");
        env.put("PROOT_TMP_DIR", trace.getPath());
        if (exitKill) env.put("PROOT_EXITKILL", "1");
    }
}
