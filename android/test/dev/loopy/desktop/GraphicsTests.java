package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.SystemClock;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONObject;

/** App-UID EGL evidence and the distinct visible Wayland GL output boundary. */
final class GraphicsTests {
    private final Instrumentation runner;
    private final boolean forceProxyGles;
    final JSONObject evidence = new JSONObject();
    GraphicsTests(Instrumentation runner, boolean forceProxyGles) {
        this.runner = runner; this.forceProxyGles = forceProxyGles;
    }

    void guestGraphicsSelectsVerifiedSoftware() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            JSONObject report = GuestGraphicsStatus.read(runner.getTargetContext(), desktop.token);
            require(report.optInt("uid") == android.os.Process.myUid(), "graphics probe escaped app UID");
            String selected = report.optString("selected");
            require(selected.equals("llvmpipe") || selected.equals("softpipe"), "CPU GL unavailable: " + report);
            boolean verified = false;
            JSONArray providers = report.getJSONArray("providers");
            for (int i = 0; i < providers.length(); i++) {
                JSONObject provider = providers.getJSONObject(i);
                if (selected.equals(provider.optString("id")))
                    verified = provider.optBoolean("pixelVerified") && !provider.optBoolean("presentationVerified")
                        && provider.optString("renderer").toLowerCase(java.util.Locale.ROOT).startsWith(selected);
            }
            require(verified, "software GL lacks real pixel evidence");
            evidence.put("guest_graphics_report", report);
            evidence.put("host_output_renderer", NativeBridge.diagnostics());
        }
    }

    void guestOpenGlPixelsReachDesktop() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.guest("/bin/rm", "-f", "/tmp/loopy-gl-window.json");
            desktop.sway("exec /usr/local/bin/loopy-gl /usr/bin/python3 /usr/local/lib/loopy/graphics_demo.py");
            JSONObject proof = new JSONObject();
            long until = SystemClock.elapsedRealtime() + 20000;
            do {
                RuntimeResult read = desktop.guest("/bin/cat", "/tmp/loopy-gl-window.json");
                if (read.exitCode == 0) {
                    proof = new JSONObject(read.stdout);
                    if (desktop.token.equals(proof.optString("token"))) break;
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put("gtk_gl_proof", proof);
            String provider = proof.optString("provider");
            require(desktop.token.equals(proof.optString("token")) && proof.optBoolean("pixelVerified")
                && proof.optInt("uid") == android.os.Process.myUid()
                && ("llvmpipe".equals(provider) || "softpipe".equals(provider))
                && proof.optString("renderer").toLowerCase(java.util.Locale.ROOT).startsWith(provider),
                "GTK GL output failed: " + proof);
            JSONObject window = desktop.waitWindow("graphics_demo.py", "OpenGL compatibility", 10000);
            JSONObject rect = window.getJSONObject("rect");
            int x = rect.getInt("x") + rect.getInt("width") / 2;
            int y = rect.getInt("y") + rect.getInt("height") / 2;
            int pixel = 0;
            until = SystemClock.elapsedRealtime() + 8000;
            do {
                pixel = SurfacePixels.pixel(desktop.activity.terminalSurface(), x, y);
                if (pixel == 0xff336699) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put("gtk_gl_display_argb", Integer.toHexString(pixel));
            evidence.put("gtk_gl_process", desktop.process(window));
            require(pixel == 0xff336699, "GL rendered pixels did not reach Android Surface: " + Integer.toHexString(pixel));
        }
    }

    void graphicsDiagnosticsRejectForeignIdentity() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        Path ipc = runner.getTargetContext().getFilesDir().toPath().resolve("wayland");
        Files.createDirectories(ipc);
        Path file = ipc.resolve("graphics-" + token + ".json");
        try {
            JSONObject report = new JSONObject().put("schema", 1).put("uid", 2000).put("token", token).put("selected", "llvmpipe");
            TextFiles.writeString(file, report.toString());
            require(GuestGraphicsStatus.read(runner.getTargetContext(), token).length() == 0, "shell identity trusted as app GPU");
            report.put("uid", android.os.Process.myUid()).put("token", "stale");
            TextFiles.writeString(file, report.toString());
            require(GuestGraphicsStatus.read(runner.getTargetContext(), token).length() == 0, "stale session GPU proof trusted");
            evidence.put("foreign_uid_and_stale_token_rejected", true);
        } finally { Files.deleteIfExists(file); }
    }
    void guestVirglWindowUsesVerifiedProxyOrFallback() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            JSONObject report = GuestGraphicsStatus.read(runner.getTargetContext(), desktop.token);
            boolean proxy = false;
            JSONArray providers = report.getJSONArray("providers");
            for (int i = 0; i < providers.length(); i++) {
                JSONObject p = providers.getJSONObject(i);
                if ("virpipe".equals(p.optString("id")))
                    proxy = "ready".equals(p.optString("status")) && p.optBoolean("pixelVerified");
            }
            desktop.guest("/bin/rm", "-f", "/tmp/loopy-gl-window.json");
            evidence.put("virgl_window_gdk_es_override", forceProxyGles);
            desktop.sway("exec /usr/local/bin/loopy-gl " + (proxy ? "--virgl " : "")
                + (proxy && forceProxyGles ? "/usr/bin/env GDK_GL=gles " : "")
                + "/usr/bin/python3 /usr/local/lib/loopy/graphics_demo.py");
            JSONObject proof = new JSONObject();
            long until = SystemClock.elapsedRealtime() + 20000;
            do {
                RuntimeResult read = desktop.guest("/bin/cat", "/tmp/loopy-gl-window.json");
                if (read.exitCode == 0) {
                    proof = new JSONObject(read.stdout);
                    if (desktop.token.equals(proof.optString("token"))) break;
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put("virgl_window_session_report", report);
            evidence.put("virgl_window_proof", proof);
            if (proxy && "cairo".equals(proof.optString("selected"))) {
                require(desktop.token.equals(proof.optString("token")) && !proof.optBoolean("pixelVerified")
                    && "virpipe".equals(proof.optString("provider"))
                    && proof.optInt("uid") == android.os.Process.myUid()
                    && !proof.optString("reason").isEmpty(), "proxy failure has no explicit fallback: " + proof);
                JSONObject window = desktop.waitWindow("graphics_demo.py", "OpenGL compatibility", 10000);
                require(desktop.pixels(window) != 0 && desktop.activity.activeFullSurface()
                    && desktop.token.equals(desktop.activity.desktopSessionToken()),
                    "proxy failure did not preserve the visible Cairo window and Linux session");
                evidence.put("virgl_window_process", desktop.process(window));
                evidence.put("virgl_window_proxy_used", false);
                evidence.put("virgl_window_presentation_supported", false);
                evidence.put("virgl_window_failure_same_session", true);
                return;
            }
            String provider = proof.optString("provider");
            require(desktop.token.equals(proof.optString("token")) && proof.optBoolean("pixelVerified")
                && proof.optInt("uid") == android.os.Process.myUid()
                && (proxy ? "virpipe".equals(provider) && proof.optString("renderer").startsWith("virgl")
                    : ("llvmpipe".equals(provider) || "softpipe".equals(provider))),
                "verified proxy/window or CPU fallback failed: " + proof);
            JSONObject window = desktop.waitWindow("graphics_demo.py", "OpenGL compatibility", 10000);
            JSONObject rect = window.getJSONObject("rect");
            int x = rect.getInt("x") + rect.getInt("width") / 2;
            int y = rect.getInt("y") + rect.getInt("height") / 2;
            int pixel = 0;
            until = SystemClock.elapsedRealtime() + 8000;
            do {
                pixel = SurfacePixels.pixel(desktop.activity.terminalSurface(), x, y);
                if (pixel == 0xff336699) break;
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            evidence.put("virgl_window_display_argb", Integer.toHexString(pixel));
            evidence.put("virgl_window_process", desktop.process(window));
            evidence.put("virgl_window_proxy_used", proxy);
            evidence.put("virgl_window_presentation_supported", proxy);
            require(pixel == 0xff336699, "verified GL window missed Android Surface");
        }
    }
    void guestGlFailureShowsCairoFallback() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            desktop.guest("/bin/rm", "-f", "/tmp/loopy-gl-window.json");
            desktop.sway("exec /usr/bin/env GDK_GL=disable LOOPY_GL_PROVIDER=cairo /usr/bin/python3 /usr/local/lib/loopy/graphics_demo.py");
            JSONObject proof = new JSONObject();
            long until = SystemClock.elapsedRealtime() + 15000;
            do {
                RuntimeResult read = desktop.guest("/bin/cat", "/tmp/loopy-gl-window.json");
                if (read.exitCode == 0) {
                    proof = new JSONObject(read.stdout);
                    if (desktop.token.equals(proof.optString("token"))) break;
                }
                SystemClock.sleep(100);
            } while (SystemClock.elapsedRealtime() < until);
            require(desktop.token.equals(proof.optString("token")) && "cairo".equals(proof.optString("selected"))
                && !proof.optBoolean("pixelVerified") && !proof.optString("reason").isEmpty(), "GL failure did not produce Cairo fallback: " + proof);
            JSONObject window = desktop.waitWindow("graphics_demo.py", "OpenGL compatibility", 10000);
            require(desktop.pixels(window) != 0 && desktop.activity.activeFullSurface(), "fallback diagnostic window did not remain usable");
            require(desktop.token.equals(desktop.activity.desktopSessionToken()), "GL failure restarted Linux");
            evidence.put("gtk_gl_failure_cairo_fallback", proof);
            evidence.put("gtk_gl_failure_same_session", true);
        }
    }
    void virglServerProbeAndShutdown() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        NativeGraphicsServer server = NativeGraphicsServer.start(runner.getTargetContext(), token);
        try {
            evidence.put("virgl_server_start", server.status());
            require(!server.guestSocket().isEmpty(), "APK VirGL transport unavailable: " + server.status());
            RuntimeResult result;
            try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
                result = runtime.run(java.util.Arrays.asList("/usr/bin/python3",
                    "/usr/local/lib/loopy/graphics_probe.py", "--virgl-socket", server.guestSocket()), 25000);
            }
            require(result.exitCode == 0 && !result.timedOut && !result.truncated, "VirGL probe did not fall back: " + result.stderr);
            JSONObject report = new JSONObject(result.stdout);
            require(report.optInt("uid") == android.os.Process.myUid(), "VirGL guest escaped app UID");
            evidence.put("virgl_guest_probe", report);
            boolean attempted = false;
            JSONArray providers = report.getJSONArray("providers");
            for (int i = 0; i < providers.length(); i++) {
                JSONObject provider = providers.getJSONObject(i);
                if ("virpipe".equals(provider.optString("id")))
                    attempted = "ready".equals(provider.optString("status")) || "failed".equals(provider.optString("status"));
            }
            require(attempted && ("llvmpipe".equals(report.optString("selected")) || "softpipe".equals(report.optString("selected"))),
                "VirGL did not preserve the verified CPU route: " + report);
        } finally {
            server.close();
            evidence.put("virgl_server_closed", server.status());
            java.lang.reflect.Field owned = NativeGraphicsServer.class.getDeclaredField("owned");
            owned.setAccessible(true);
            Object process = owned.get(server);
            if (process != null) {
                for (String stream : new String[]{"err", "out"}) {
                    java.lang.reflect.Field errors = process.getClass().getDeclaredField(stream);
                    errors.setAccessible(true);
                    ProcessOutput output = (ProcessOutput) errors.get(process);
                    if (output != null) evidence.put("virgl_server_diagnostic_" + stream,
                        output.text.substring(0, Math.min(8192, output.text.length())));
                }
            }
            evidence.put("virgl_server_termination_confirmed", server.terminationConfirmed());
            require(server.terminationConfirmed(), "owned VirGL server remains alive");
        }
    }
    private static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
}
