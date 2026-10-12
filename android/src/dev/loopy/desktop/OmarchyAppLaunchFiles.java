package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Derive pinned app transports for the Android session; keep the installed image intact. */
final class OmarchyAppLaunchFiles {
    private static final String SOURCE = "usr/share/omarchy/";
    private static final String EXEC = OmarchySessionBridge.GUEST + "/loopy-app-launch --";
    private static final String BROWSER_ARGS = " \"$browser_exec\" \"${@/--private/$private_flag}\"";
    private static final String BROWSER_EXEC = "/usr/bin/python -B " + OmarchySessionBridge.GUEST
        + "/browser_launch.py --" + BROWSER_ARGS + " </dev/null >/dev/null 2>&1 &";
    private static final String BROWSER_SCOPE = "systemd-run --user --quiet --collect --unit=\"omarchy-browser-$(date +%s%N)\" \\\n"
        + "    --property=StandardOutput=null --property=StandardError=null \\\n"
        + "    uwsm-app --" + BROWSER_ARGS;

    static Map<String, byte[]> artifacts(Context context, Path root) throws IOException {
        Map<String, byte[]> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : sources(context).entrySet()) {
            Path source = root.resolve(SOURCE + entry.getKey());
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                    || !source.toRealPath().equals(root.toRealPath().resolve(SOURCE + entry.getKey())))
                throw new IOException("Regular original Omarchy app caller required: " + entry.getKey());
            byte[] original;
            try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                original = OmarchySessionBridge.bounded(input);
            }
            if (!OmarchySessionBridge.hash(original).equals(entry.getValue()))
                throw new IOException("Pinned Omarchy app caller preimage differs: " + entry.getKey());
            String text = new String(original, StandardCharsets.UTF_8);
            String derived = text;
            if (entry.getKey().equals("bin/omarchy-launch-browser")) {
                if (text.indexOf(BROWSER_SCOPE) < 0 || text.indexOf(BROWSER_SCOPE) != text.lastIndexOf(BROWSER_SCOPE))
                    throw new IOException("Unique original browser scope transport required");
                derived = text.replace(BROWSER_SCOPE, BROWSER_EXEC);
            }
            derived = derived.replace("uwsm-app --", EXEC).replace("uwsm app --", EXEC);
            if (text.equals(derived)) throw new IOException("Original UWSM call required: " + entry.getKey());
            result.put(filename(entry.getKey()), derived.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream input = context.getAssets().open("omarchy-bridge/loopy-app-launch")) {
            result.put("loopy-app-launch", OmarchySessionBridge.bounded(input));
        }
        return result;
    }

    static void addBinds(Context context, Path bridge, List<String> arguments) throws IOException {
        for (String relative : sources(context).keySet())
            arguments.add("--bind=" + bridge.resolve(filename(relative)) + ":/" + SOURCE + relative);
    }

    static boolean executable(String name) {
        return name.equals("loopy-app-launch") || name.startsWith("launch-bin_");
    }

    private static String filename(String relative) { return "launch-" + relative.replace('/', '_'); }

    private static Map<String, String> sources(Context context) throws IOException {
        String text;
        try (InputStream input = context.getAssets().open("omarchy-bridge/app-launch-sources.sha256")) {
            text = new String(OmarchySessionBridge.bounded(input), StandardCharsets.US_ASCII);
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : text.split("\n")) {
            if (!line.matches("[0-9a-f]{64}  (bin/[a-z0-9-]+|shell/services/AppLibrary\\.qml)"))
                throw new IOException("Invalid pinned Omarchy app caller entry");
            if (result.put(line.substring(66), line.substring(0, 64)) != null || result.size() > 64)
                throw new IOException("Duplicate or excessive Omarchy app callers");
        }
        if (result.isEmpty()) throw new IOException("Pinned Omarchy app callers required");
        return result;
    }

    private OmarchyAppLaunchFiles() { }
}
