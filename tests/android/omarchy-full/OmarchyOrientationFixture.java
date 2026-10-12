package dev.loopy.desktop;

import android.content.Context;
import android.view.Surface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** A finite public red-above-green Qt layer tests the real Android output origin. */
final class OmarchyOrientationFixture {
    static void verify(Context context, Path directory, String guest, List<String> environment,
            OmarchyControlFixture control, Surface surface, JSONObject report) throws Exception {
        Path qml = Files.createDirectory(directory.resolve("orientation"));
        try (java.io.InputStream source = context.getAssets().open("orientation.qml")) {
            Files.copy(source, qml.resolve("shell.qml"));
        }
        List<String> command = new ArrayList<>(environment);
        command.addAll(List.of("/usr/bin/quickshell", "-n", "-p", guest + "/orientation"));
        int pid = control.spawn(command);
        report.put("qt_client_pid", pid).put("native_frames_before", NativeBridge.frameCount());
        long until = android.os.SystemClock.elapsedRealtime() + 15000;
        while (!control.layer("loopy-owned-output-orientation", true)
                && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        report.put("layers_after_launch", new JSONObject(control.control(true, "layers")));
        if (!control.layer("loopy-owned-output-orientation", true))
            throw new AssertionError("actual orientation layer must map before pixel acceptance");
        android.graphics.Rect bounds = physicalBounds(control, pid);
        JSONObject pixels = new JSONObject();
        until = android.os.SystemClock.elapsedRealtime() + 10000;
        while (android.os.SystemClock.elapsedRealtime() < until) {
            pixels = OmarchySurfaceWitness.orientation(surface, bounds);
            if (pixels.optInt("orientation_top_red") == 3 && pixels.optInt("orientation_bottom_green") == 3) break;
            Thread.sleep(40);
        }
        report.put("pixels", pixels).put("native_frames_after", NativeBridge.frameCount());
        if (pixels.optInt("orientation_top_red") != 3 || pixels.optInt("orientation_bottom_green") != 3) {
            Path capture = directory.resolve("orientation-focus.png");
            OmarchySurfaceWitness.captureFocus(surface, capture);
            report.put("failure_surface_capture", capture.toString());
            throw new AssertionError("real Qt top-red/bottom-green must survive Android Hyprland SHM output: " + pixels);
        }
        until = android.os.SystemClock.elapsedRealtime() + 35000;
        while (control.control(true, "layers").contains("loopy-owned-output-orientation")
                && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
        if (control.control(true, "layers").contains("loopy-owned-output-orientation"))
            throw new AssertionError("finite orientation client must quit and release its layer");
        report.put("finite_client_layer_released", true);
    }

    private static android.graphics.Rect physicalBounds(OmarchyControlFixture control, int pid) throws Exception {
        org.json.JSONArray monitors = new org.json.JSONArray(control.control(true, "monitors"));
        if (monitors.length() != 1) throw new AssertionError("one owned output required for orientation witness");
        JSONObject monitor = monitors.getJSONObject(0);
        double scale = monitor.getDouble("scale");
        if (monitor.getInt("width") != 640 || monitor.getInt("height") != 360 || monitor.getInt("x") != 0
                || monitor.getInt("y") != 0 || monitor.getInt("transform") != 0 || !(scale > 0 && scale <= 4))
            throw new AssertionError("actual unrotated 640x360 owned output geometry required");
        JSONObject levels = new JSONObject(control.control(true, "layers")).getJSONObject(monitor.getString("name"))
            .getJSONObject("levels");
        for (java.util.Iterator<String> keys = levels.keys(); keys.hasNext();) {
            org.json.JSONArray layers = levels.getJSONArray(keys.next());
            for (int i = 0; i < layers.length(); i++) {
                JSONObject layer = layers.getJSONObject(i);
                if (layer.optInt("pid") != pid || !"loopy-owned-output-orientation".equals(layer.optString("namespace"))) continue;
                return new android.graphics.Rect((int)Math.round(layer.getDouble("x") * scale),
                    (int)Math.round(layer.getDouble("y") * scale),
                    (int)Math.round((layer.getDouble("x") + layer.getDouble("w")) * scale),
                    (int)Math.round((layer.getDouble("y") + layer.getDouble("h")) * scale));
            }
        }
        throw new AssertionError("mapped orientation layer must belong to the spawned public Qt client");
    }
}
