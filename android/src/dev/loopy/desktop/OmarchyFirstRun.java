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

/** Keep original first-run actions, remembering only successfully delivered notices. */
final class OmarchyFirstRun {
    private static final String SOURCE = "usr/share/omarchy/install/user/first-run/";
    private static final String EXEC = "/usr/bin/python -B " + OmarchySessionBridge.GUEST + "/notice_once.py ";
    private static final Map<String, String> ORIGINALS = Map.of(
        "welcome", "5af96d56c60922d341be61cdc0d7b0fb36cfea0bec8050fadc3db16da198d318",
        "wifi", "4cc2621157be1efe6d449d1daa7b28d588e4a8e46127de493da03749af1ae5a7");

    static Map<String, byte[]> artifacts(Context context, Path root) throws IOException {
        Map<String, byte[]> artifacts = new LinkedHashMap<>();
        for (String name : List.of("welcome", "wifi")) {
            Path source = root.resolve(SOURCE + name + ".sh");
            if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                    || !source.toRealPath().equals(root.toRealPath().resolve(SOURCE + name + ".sh")))
                throw new IOException("Regular original first-run notice source required");
            byte[] original;
            try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
                original = OmarchySessionBridge.bounded(input);
            }
            if (!OmarchySessionBridge.hash(original).equals(ORIGINALS.get(name)))
                throw new IOException("Pinned first-run notice preimage differs: " + name);
            String text = new String(original, StandardCharsets.UTF_8);
            if (name.equals("welcome")) {
                text = replace(text, "omarchy-notification-send", EXEC + "welcome");
            } else {
                for (String kind : List.of("wifi", "update"))
                    text = replace(text, "notify_" + kind + "() {\n  omarchy-notification-send",
                        "notify_" + kind + "() {\n  " + EXEC + kind);
            }
            artifacts.put("notice-" + name + ".sh", text.getBytes(StandardCharsets.UTF_8));
        }
        try (InputStream input = context.getAssets().open("omarchy-bridge/notice_once.py")) {
            artifacts.put("notice_once.py", OmarchySessionBridge.bounded(input));
        }
        return artifacts;
    }

    static void addBinds(Path bridge, List<String> arguments) {
        for (String name : List.of("welcome", "wifi"))
            arguments.add("--bind=" + bridge.resolve("notice-" + name + ".sh") + ":/" + SOURCE + name + ".sh");
    }

    private static String replace(String text, String anchor, String replacement) throws IOException {
        int first = text.indexOf(anchor);
        if (first < 0 || first != text.lastIndexOf(anchor))
            throw new IOException("Unique original first-run notice required");
        return text.replace(anchor, replacement);
    }

    private OmarchyFirstRun() { }
}
