package dev.loopy.desktop;

import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Keep early commands in the original shell while Android's slower registry scan runs. */
final class OmarchyShellStartup {
    private static final String SOURCE = "usr/share/omarchy/shell/shell.qml";
    private static final String ORIGINAL = "e55c86f973d80979ae84d480a8d231ecef77f389d39a874277498925fb87cee8";
    private static final String MENU = "usr/share/omarchy/shell/plugins/menu/Menu.qml";
    private static final String MENU_ORIGINAL = "a9d924347c3bdbde8f388dfa8dd0bba9956714e810d06530d2248251a892e479";
    private static final String NETWORK = "usr/share/omarchy/shell/plugins/panels/network/Panel.qml";
    private static final String NETWORK_ORIGINAL = "e7405c32c4ba824a7b8320d1742e418da2e03b0831e3673ab01ab4a5e4f341b9";

    static Map<String, byte[]> artifacts(Context context, Path root) throws IOException {
        String text = original(root, SOURCE, ORIGINAL);
        text = append(text, "import \"services/AuthServiceStore.js\" as AuthServiceStore\n",
            "import \"file://" + OmarchySessionBridge.GUEST + "\" as LoopyAndroid\n");
        text = append(text, "  property PluginRegistry pluginRegistry: PluginRegistry { }\n",
            "  property LoopyAndroid.PluginStartupQueue loopyPluginStartup: LoopyAndroid.PluginStartupQueue {\n"
            + "    host: shell\n    registry: shell.pluginRegistry\n  }\n");
        for (String action : new String[]{"summon", "hide", "toggle"}) {
            String parameters = action.equals("hide") ? "pluginId" : "pluginId, payloadJson";
            String payload = action.equals("hide") ? "\"\"" : "payloadJson";
            text = append(text, "  function " + action + "(" + parameters + ") {\n",
                "    var held = loopyPluginStartup.intercept(\"" + action + "\", pluginId, " + payload + ")\n"
                + "    if (held !== 0) return held > 0\n");
        }
        text = append(text, "  function summon(pluginId, payloadJson) {\n",
            "    if (pluginId === \"omarchy.network\" || pluginId === \"network\") {\n"
            + "      Util.execArgv([\"/usr/bin/python\", \"-B\", \"" + OmarchySessionBridge.GUEST
            + "/platform_action.py\", \"wifi\"])\n      return true\n    }\n");
        Map<String, byte[]> artifacts = new LinkedHashMap<>();
        artifacts.put("shell.qml", text.getBytes(StandardCharsets.UTF_8));
        String menu = append(original(root, MENU, MENU_ORIGINAL), "import \"MenuModel.js\" as MenuModel\n",
            "import \"file://" + OmarchySessionBridge.GUEST + "\" as LoopyAndroid\n");
        menu = append(menu, "  id: root\n",
            "  property LoopyAndroid.MenuStartupQueue loopyMenuStartup: LoopyAndroid.MenuStartupQueue { host: root }\n");
        menu = append(menu, "  function open(payloadJson) {\n",
            "    if (loopyMenuStartup.defer(payloadJson)) return\n");
        menu = append(menu, "  function close() {\n", "    loopyMenuStartup.cancel()\n");
        artifacts.put("Menu.qml", menu.getBytes(StandardCharsets.UTF_8));
        // The bar and panel-specific IPC call root.open directly, bypassing shell.summon.
        String network = append(original(root, NETWORK, NETWORK_ORIGINAL), "  id: root\n",
            "  function open() {\n"
            + "    Util.execArgv([\"/usr/bin/python\", \"-B\", \"" + OmarchySessionBridge.GUEST
            + "/platform_action.py\", \"wifi\"])\n  }\n");
        network = append(network, "  function toggleNetwork() {\n", "    root.open()\n    return\n");
        artifacts.put("NetworkPanel.qml", network.getBytes(StandardCharsets.UTF_8));
        for (String name : new String[]{"PluginStartupQueue.qml", "MenuStartupQueue.qml", "platform_action.py"}) {
            try (InputStream input = context.getAssets().open("omarchy-bridge/" + name)) {
                artifacts.put(name, OmarchySessionBridge.bounded(input));
            }
        }
        return artifacts;
    }

    private static String original(Path root, String relative, String expected) throws IOException {
        Path source = root.resolve(relative);
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)
                || !source.toRealPath().equals(root.toRealPath().resolve(relative)))
            throw new IOException("Regular original Omarchy shell required: " + relative);
        byte[] bytes;
        try (InputStream input = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
            bytes = OmarchySessionBridge.bounded(input);
        }
        if (!OmarchySessionBridge.hash(bytes).equals(expected))
            throw new IOException("Pinned Omarchy shell preimage differs: " + relative);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String append(String text, String anchor, String addition) throws IOException {
        int start = text.indexOf(anchor);
        if (start < 0 || start != text.lastIndexOf(anchor))
            throw new IOException("Unique original shell startup anchor required");
        return text.substring(0, start + anchor.length()) + addition + text.substring(start + anchor.length());
    }

    private OmarchyShellStartup() { }
}
