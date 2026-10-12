package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.List;

/** Select the verified current GPU transport; the watchdog owns one software recovery. */
final class OmarchyGraphics {
    private static final String READY = "LOOPY_OMARCHY_GPU_READY_V1\t";
    private static final String PIXELS = "\tvirgl (Adreno (TM) 830)\t51,102,153,255\n";

    static List<String> select(RuntimeSession session, List<String> baseEnvironment, String currentSocket) {
        // The caller supplies only the context-isolated packaged server's socket.
        // Foreign tokens are outside the watchdog's owned GPU recovery boundary.
        String token = null;
        for (String value : baseEnvironment) {
            if (!value.startsWith("LOOPY_SESSION=")) continue;
            if (token != null) return new ArrayList<>(baseEnvironment);
            token = value.substring("LOOPY_SESSION=".length());
        }
        if (token == null || !token.matches("[A-Za-z0-9-]{1,64}")
                || !("/run/loopy/virgl-" + token + ".sock").equals(currentSocket))
            return new ArrayList<>(baseEnvironment);
        return selectDiagnostic(session, baseEnvironment, currentSocket);
    }

    /** Explicit diagnostic route; this preflight does not grant production GUI acceptance. */
    static List<String> selectDiagnostic(RuntimeSession session, List<String> baseEnvironment, String currentSocket) {
        List<String> selected = new ArrayList<>(baseEnvironment);
        if (currentSocket == null || !currentSocket.matches("/run/loopy/virgl-[A-Za-z0-9-]{1,64}\\.sock"))
            return selected;
        List<String> accelerated = new ArrayList<>(baseEnvironment);
        accelerated.add("GALLIUM_DRIVER=virpipe");
        accelerated.add("VTEST_SOCKET_NAME=" + currentSocket);
        // GTK realizes its shared paint context before GLArea's use_es flag.
        accelerated.add("GDK_GL=gles");
        List<String> probe = new ArrayList<>(accelerated);
        probe.add("EGL_PLATFORM=surfaceless");
        probe.addAll(List.of("/usr/bin/python", "-B", OmarchySessionBridge.GUEST + "/gpu_probe.py",
            "--socket", currentSocket));
        try {
            RuntimeResult result = session.run(probe, 10000);
            if (result.exitCode == 0 && !result.timedOut && !result.truncated
                    && (READY + currentSocket + PIXELS).equals(result.stdout))
                return accelerated;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            // A failed preflight keeps the already prepared software environment.
        }
        return selected;
    }

    private OmarchyGraphics() { }
}
