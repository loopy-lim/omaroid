package dev.loopy.desktop;

import android.app.Instrumentation;
import android.os.Bundle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.json.JSONObject;
import static dev.loopy.desktop.DesktopTestSession.require;

/** A real guest SSH client exchange with a separately owned loopback fixture. */
final class RemoteConnectionTests {
    private final Instrumentation runner;
    private final Bundle arguments;
    final JSONObject evidence = new JSONObject();
    RemoteConnectionTests(Instrumentation runner, Bundle arguments) {
        this.runner = runner; this.arguments = arguments == null ? new Bundle() : new Bundle(arguments);
    }

    void remoteMenuOpensNativeWaylandConnectionWindow() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            evidence.put("remote_expected_app_id", "remote_connections.py");
            desktop.launch("remote");
            JSONObject window = desktop.waitWindow("remote_connections.py", "원격 SSH 연결", 30000);
            evidence.put("remote_window", window);
            evidence.put("remote_process", desktop.process(window));
            evidence.put("remote_surface_region_hash", desktop.pixels(window));
            RuntimeResult options = desktop.guest("/usr/bin/python3", "-c",
                "import sys;sys.path.insert(0,'/usr/local/lib/loopy');import remote_connections as r;"
                + "import json;print(json.dumps(r.ssh_argv(r.profile('127.0.0.1','loopy-fixture',22))))");
            require(options.exitCode == 0 && options.stdout.contains("StrictHostKeyChecking=ask")
                && options.stdout.contains("ServerAliveInterval=30"), "remote menu has no guarded SSH command");
            evidence.put("remote_actual_guest_argv", new org.json.JSONArray(options.stdout));
        }
    }

    void sshClientExchangesAuthenticatedLoopbackWitness() throws Exception {
        String portText = arguments.getString("ssh_fixture_port", "");
        String key = arguments.getString("ssh_fixture_key", "");
        String nonce = arguments.getString("ssh_fixture_nonce", "");
        require(portText.matches("[0-9]{1,5}"), "owned localhost SSH fixture port argument is missing");
        int port = Integer.parseInt(portText);
        require(port >= 1024 && port <= 65535, "fixture must use an unprivileged loopback port");
        require(key.matches("ssh-rsa [A-Za-z0-9+/]{200,1024}={0,2}"), "fixture host public key is missing or invalid");
        require(nonce.matches("[0-9a-f]{32}"), "owned localhost SSH fixture nonce is missing");
        Path root = RootfsInstaller.install(runner.getTargetContext());
        String fixture = "loopy-ssh-known-" + UUID.randomUUID();
        Path known = root.resolve("tmp").resolve(fixture);
        Files.write(known, ("[127.0.0.1]:" + port + " " + key + "\n").getBytes(StandardCharsets.UTF_8));
        try (RuntimeSession runtime = new RuntimeSession(runner.getTargetContext())) {
            RuntimeResult identity = runtime.run(Arrays.asList("/usr/bin/python3", "/usr/local/lib/loopy/identity.py"), 15000);
            require(identity.exitCode == 0, "ordinary guest UID was not registered for OpenSSH: " + identity.stderr);
            RuntimeResult version = runtime.run(Arrays.asList("/usr/bin/ssh", "-V"), 15000);
            require(version.exitCode == 0 && version.stderr.contains("OpenSSH_10.0"), "pinned guest SSH client is missing");
            List<String> command = new ArrayList<>(Arrays.asList("/usr/bin/ssh", "-T", "-F", "none",
                "-o", "StrictHostKeyChecking=yes", "-o", "UserKnownHostsFile=/tmp/" + fixture,
                "-o", "BatchMode=yes", "-o", "PreferredAuthentications=none", "-o", "ConnectTimeout=8",
                "-o", "ServerAliveInterval=2", "-o", "ServerAliveCountMax=2", "-p", portText,
                "-l", "loopy-fixture", "--", "127.0.0.1", "loopy-remote-witness"));
            RuntimeResult result = runtime.run(command, 20000);
            evidence.put("ssh_fixture_port", port);
            evidence.put("ssh_client_version", version.stderr.trim());
            evidence.put("ssh_client_android_uid", android.os.Process.myUid());
            evidence.put("ssh_loopback_exit_code", result.exitCode);
            evidence.put("ssh_loopback_stdout", result.stdout);
            evidence.put("ssh_loopback_stderr", result.stderr);
            evidence.put("ssh_loopback_timed_out", result.timedOut);
            require(result.exitCode == 0 && !result.timedOut && !result.truncated
                && result.stdout.equals("LOOPY_REMOTE_SSH:" + nonce + "\n"),
                "real guest SSH exchange failed: " + result.stderr);
            evidence.put("ssh_authenticated_loopback_witness", true);
            evidence.put("ssh_host_key_checking", "yes; ephemeral fixture public key only");
            evidence.put("ssh_production_authentication", "interactive host confirmation/password or existing user keys; not tested by none-auth fixture");
        } finally {
            Files.deleteIfExists(known);
            evidence.put("ssh_owned_known_hosts_cleanup", !Files.exists(known));
        }
    }

    void remoteVncDisplaysPixelsAndReturnsNativeInput() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence);
             RemoteFrameFixture peer = new RemoteFrameFixture(runner.getTargetContext())) {
            desktop.launch("remote-desktop");
            JSONObject form = desktop.waitWindow("remote_desktop.py", "원격 화면", 30000);
            evidence.put("remote_screen_form_process", desktop.process(form));
            int port = peer.await(15000, false).getInt("port");
            require(port > 1024 && port <= 65535, "RFB fixture endpoint is invalid");
            Path script = peer.directory.resolve("connect.py");
            TextFiles.writeString(script, "import sys\nsys.path.insert(0,'/usr/local/lib/loopy')\n"
                + "import remote_desktop as r\nr.connect(r.profile('VNC','127.0.0.1',''," + port + "))\n");
            desktop.sway("exec /usr/bin/python3 " + peer.guestDirectory + "/connect.py");
            JSONObject window = desktop.waitWindow("org.remmina.Remmina", "VNC", 30000);
            desktop.sway("[con_id=" + window.getLong("id") + "] fullscreen enable");
            window = desktop.waitWindow("org.remmina.Remmina", "VNC", 15000);
            JSONObject rect = window.getJSONObject("rect");
            int x = rect.getInt("x") + rect.getInt("width") / 2;
            int y = rect.getInt("y") + rect.getInt("height") / 2;
            int pixel = 0;
            long until = android.os.SystemClock.elapsedRealtime() + 15000;
            do {
                pixel = SurfacePixels.pixel(desktop.activity.terminalSurface(), x, y);
                if (pixel == 0xff336699) break;
                android.os.SystemClock.sleep(100);
            } while (android.os.SystemClock.elapsedRealtime() < until);
            evidence.put("remote_vnc_display_argb", Integer.toHexString(pixel));
            evidence.put("remote_vnc_process", desktop.process(window));
            require(pixel == 0xff336699, "remote framebuffer did not reach Android Surface");
            long now = android.os.SystemClock.uptimeMillis();
            for (int action : new int[]{android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP}) {
                android.view.MotionEvent event = android.view.MotionEvent.obtain(now,
                    android.os.SystemClock.uptimeMillis(), action, x, y, 0);
                event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                runner.runOnMainSync(() -> desktop.activity.terminalSurface().onTouchEvent(event));
                event.recycle();
            }
            desktop.key(android.view.KeyEvent.KEYCODE_A);
            desktop.key(android.view.KeyEvent.KEYCODE_ENTER);
            JSONObject witness = peer.await(15000, true);
            require(witness.optBoolean("handshake") && witness.getInt("pixels_sent") >= 76800
                && witness.getInt("uid") == android.os.Process.myUid(), "invalid loopback RFB witness");
            evidence.put("remote_vnc_witness", witness);
            evidence.put("remote_vnc_scope", "actual Remmina Wayland/client RFB pixels and synthetic Android key/touch; loopback none-auth fixture; physical input/network/authentication unverified");
        }
    }
}
