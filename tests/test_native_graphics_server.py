"""Exercise managed native-process cleanup with real Unix sockets and bounded pipes."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
SDK = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
           or Path.home() / "Library/Android/sdk")
ANDROID_JAR = SDK / "platforms/android-36/android.jar"
APPROVED_VIRGL = ROOT / "build/virgl-context-isolation-20261008-02/arm64-v8a/libvirgl_server.so"

# Android's Context/Looper are the only host boundary; file digest and child lifetime stay real.
BOUNDARIES = {
    "android/content/Context.java": """package android.content;
public class Context {
 private final java.io.File files,nativeDir;
 public Context(java.io.File files,java.io.File nativeDir){this.files=files;this.nativeDir=nativeDir;}
 public java.io.File getFilesDir(){return files;}
 public android.content.pm.ApplicationInfo getApplicationInfo(){
  android.content.pm.ApplicationInfo info=new android.content.pm.ApplicationInfo();
  info.nativeLibraryDir=nativeDir.toString();return info;}
}
""",
    "android/content/pm/ApplicationInfo.java": "package android.content.pm; public class ApplicationInfo { public String nativeLibraryDir; }",
    "android/os/Looper.java": """package android.os; public class Looper {
 private static final Looper MAIN=new Looper();
 public static Looper myLooper(){return null;} public static Looper getMainLooper(){return MAIN;}
}
""",
}

HARNESS = r'''
package dev.loopy.desktop;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.RandomAccessFile;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NativeGraphicsServerTests {
    static Class<?> managed, paths;
    static Object call(Object receiver, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = managed.getDeclaredMethod(name, types); method.setAccessible(true);
        return method.invoke(receiver, args);
    }
    static void check(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
    static Object owner(File socket) throws Exception {
        Constructor<?> constructor = managed.getDeclaredConstructor(File.class); constructor.setAccessible(true);
        return constructor.newInstance(socket);
    }
    static ProcessBuilder builder(File executable, File socket) throws Exception {
        return (ProcessBuilder) call(null, "builder", new Class<?>[]{File.class,File.class}, executable, socket);
    }
    static boolean launch(Object owner, ProcessBuilder command, int wait) throws Exception {
        return (Boolean) call(owner, "launch", new Class<?>[]{ProcessBuilder.class,int.class}, command, wait);
    }
    static boolean alive(Object owner) throws Exception { return (Boolean) call(owner, "isAlive", new Class<?>[]{}); }
    static boolean ready(Object owner) throws Exception { return (Boolean) call(owner, "isReady", new Class<?>[]{}); }
    static void close(Object owner) throws Exception { call(owner, "close", new Class<?>[]{}); }
    static boolean approved(File executable) throws Exception {
        try {
            Method method = NativeGraphicsServer.class.getDeclaredMethod("approvedCompositor", File.class);
            method.setAccessible(true); return (Boolean)method.invoke(null, executable);
        } catch (NoSuchMethodException missing) {
            throw new AssertionError("packaged compositor must verify bounded ordinary ELF bytes before enabling its socket", missing);
        }
    }
    static String compositorSocket(NativeGraphicsServer server) throws Exception {
        try { return (String)NativeGraphicsServer.class.getMethod("compositorSocket").invoke(server); }
        catch (NoSuchMethodException missing) { throw new AssertionError("unapproved packaged bytes must not become a compositor socket", missing); }
    }
    public static void main(String[] args) throws Exception {
        try {
            managed = Class.forName("dev.loopy.desktop.NativeGraphicsServer$ManagedProcess");
            paths = Class.forName("dev.loopy.desktop.NativeGraphicsServer$PathPolicy");
        } catch (ClassNotFoundException missing) { throw new AssertionError("Managed Android graphics server is not implemented"); }
        File directory = new File(args[1]).getCanonicalFile(), executable = new File(args[2]);
        File socket = new File(directory, "virgl-session-42.sock"), marker = new File(socket + ".owner");
        if (args[0].startsWith("identity-")) {
            File nativeDir = new File(directory, "native"); nativeDir.mkdir();
            File library = new File(nativeDir, "libvirgl_server.so");
            if (!args[0].equals("identity-missing")) Files.copy(new File(args[3]).toPath(), library.toPath());
            if (args[0].equals("identity-approved")) {
                check(approved(library), "exact approved packaged VirGL bytes must enable the compositor identity");
                Object owner = owner(socket);
                Constructor<?> constructor = NativeGraphicsServer.class.getDeclaredConstructor(managed,String.class,String.class,boolean.class);
                constructor.setAccessible(true);
                NativeGraphicsServer server = (NativeGraphicsServer)constructor.newInstance(owner,"/run/loopy/virgl-session-42.sock","",approved(library));
                check(compositorSocket(server).isEmpty(), "approved identity alone cannot create live transport readiness");
                try {
                    check(launch(owner,builder(executable,socket),2000), "controlled host child must establish the owned socket");
                    Files.delete(library.toPath());
                    check(compositorSocket(server).equals("/run/loopy/virgl-session-42.sock"), "socket lookup must use start-time identity without rereading native bytes");
                    check(!server.status().contains("기본 세션은 소프트웨어"), "ready status must report transport without fixing the compositor renderer");
                } finally { server.close(); }
                check(compositorSocket(server).isEmpty() && server.guestSocket().isEmpty(), "closed transport must revoke both socket views");
            } else if (args[0].equals("identity-mismatch")) {
                try (RandomAccessFile input = new RandomAccessFile(library,"rw")) { input.seek(128); input.write(input.read() ^ 1); }
                check(!approved(library), "a same-size changed ELF must not earn compositor approval");
            } else if (args[0].equals("identity-missing")) {
                check(!approved(library), "missing native library must not earn compositor approval");
            } else if (args[0].equals("identity-symlink")) {
                File actual = new File(nativeDir,"real-server"); Files.move(library.toPath(), actual.toPath());
                Files.createSymbolicLink(library.toPath(),actual.toPath());
                check(!approved(library), "a leaf symlink to exact approved bytes must not earn approval");
                File redirected = new File(directory,"redirected-native"); Files.createSymbolicLink(redirected.toPath(),nativeDir.toPath());
                check(!approved(new File(redirected,"real-server")), "a redirected native parent must not earn approval");
            } else if (args[0].equals("identity-nonregular")) {
                Files.delete(library.toPath()); library.mkdir();
                check(!approved(library), "a native directory cannot be accepted as ordinary executable bytes");
                Files.delete(library.toPath());
                check(new ProcessBuilder("/usr/bin/mkfifo",library.toString()).start().waitFor() == 0,"host FIFO fixture failed");
                check(!approved(library), "native FIFO must be rejected before a blocking read");
            } else if (args[0].equals("identity-oversize")) {
                try (RandomAccessFile input = new RandomAccessFile(library,"rw")) { input.setLength(16L * 1024 * 1024 + 1); }
                check(!approved(library), "oversized native input must be rejected before hashing beyond its budget");
            } else throw new AssertionError("Unknown identity case");
        } else if (args[0].equals("unapproved-start")) {
            File nativeDir = new File(directory,"native"); nativeDir.mkdir();
            File library = new File(nativeDir,"libvirgl_server.so");
            Files.copy(executable.toPath(),library.toPath()); library.setExecutable(true);
            File files = new File(directory,"files"); files.mkdir();
            NativeGraphicsServer server = NativeGraphicsServer.start(new android.content.Context(files,nativeDir),"session-42");
            try {
                check(server.guestSocket().equals("/run/loopy/virgl-session-42.sock"), "identity mismatch must preserve baseline server launch and diagnostic transport");
                check(compositorSocket(server).isEmpty(), "unapproved executable must not become compositor transport");
                check(!server.terminationConfirmed(), "live diagnostic child remains under the managed lifetime");
            } finally { server.close(); }
            check(server.terminationConfirmed() && server.guestSocket().isEmpty(), "diagnostic child must still close normally");
        } else if (args[0].equals("token")) {
            Method name = paths.getDeclaredMethod("socketName", String.class); name.setAccessible(true);
            check(name.invoke(null, "session-42").equals("virgl-session-42.sock"), "token must remain inside the owned IPC prefix");
            for (String bad : new String[]{"", "../other", "token/socket", "a.b", "a_1", new String(new char[65]).replace('\0','a')}) {
                boolean rejected = false;
                try { name.invoke(null, bad); } catch (java.lang.reflect.InvocationTargetException invalid) {
                    rejected = invalid.getCause() instanceof IllegalArgumentException;
                }
                check(rejected, "unsafe session token accepted: " + bad);
            }
        } else if (args[0].equals("multi-client")) {
            ProcessBuilder command = builder(executable, socket);
            check(command.command().contains("--multi-clients"), "Hyprland and accelerated apps must share the current server concurrently");
            check(command.command().contains("--no-fork") && !command.command().contains("--no-loop-or-fork"), "multiple clients must remain inside the owned persistent server");
        } else if (args[0].equals("ready")) {
            Object owner = owner(socket);
            Class<?> nativeClass = Class.forName("dev.loopy.desktop.NativeGraphicsServer");
            Constructor<?> nativeConstructor = nativeClass.getDeclaredConstructor(managed,String.class,String.class);
            nativeConstructor.setAccessible(true);
            Object server = nativeConstructor.newInstance(owner,"/run/loopy/virgl-session-42.sock","");
            Method confirmed = nativeClass.getDeclaredMethod("terminationConfirmed"); confirmed.setAccessible(true);
            check((Boolean)confirmed.invoke(server), "an unstarted server has no live owned process");
            ProcessBuilder command = builder(executable, socket);
            check(command.environment().size() == 3 && command.environment().get("PATH").equals("/system/bin"), "host environment must not propagate");
            check("info".equals(command.environment().get("VIRGL_LOG_LEVEL")), "bounded initialized EGL diagnostics must be enabled");
            check(launch(owner, command, 2000), "native child must reach a live socket without blocking on its pipes");
            check(ready(owner) && alive(owner), "socket readiness requires a live owned process");
            check(!(Boolean)confirmed.invoke(server), "a running native server must not report termination confirmed");
            long end = System.nanoTime() + 2_000_000_000L;
            while (!new File(socket + ".drained").exists() && System.nanoTime() < end) Thread.sleep(10);
            check(new File(socket + ".drained").exists(), "both persistent output pipes must be drained beyond the retention limit");
            long before = System.nanoTime(); close(owner);
            check((System.nanoTime() - before) < 2_000_000_000L, "owned process cleanup exceeded its bounded wait");
            check(!alive(owner) && !ready(owner), "closed server must not remain ready or running");
            check((Boolean)confirmed.invoke(server), "termination confirmation must follow actual process exit");
            check(!socket.exists() && !marker.exists(), "owned socket and claim marker must be removed after exit");
            check(call(owner, "summary", new Class<?>[]{}).toString().contains("출력 제한"), "bounded output must retain truncation diagnostics");
            close(owner);
        } else if (args[0].equals("collision")) {
            Files.write(socket.toPath(), "unrelated socket owner".getBytes(StandardCharsets.UTF_8));
            Object owner = owner(socket);
            check(!launch(owner, builder(executable, socket), 100), "existing socket must prevent a second native server");
            close(owner);
            check(new String(Files.readAllBytes(socket.toPath()), StandardCharsets.UTF_8).equals("unrelated socket owner"), "cleanup deleted another owner's IPC path");
            check(!new File(socket + ".pid").exists(), "collision must not spawn a process");
        } else if (args[0].equals("timeout")) {
            Object owner = owner(socket); long before = System.nanoTime();
            check(!launch(owner, builder(executable, socket), 100), "child without a socket cannot be ready");
            check((System.nanoTime() - before) < 2_000_000_000L, "failed startup must stop within a bounded wait");
            check(!alive(owner) && !marker.exists(), "startup timeout must collect the owned child and claim");
        } else if (args[0].equals("cancel")) {
            Object owner = owner(socket); AtomicBoolean returnedReady = new AtomicBoolean(true);
            Thread starting = new Thread(() -> {
                try { returnedReady.set(launch(owner, uncheckedBuilder(executable, socket), 2000)); }
                catch (Exception error) { throw new RuntimeException(error); }
            });
            starting.start(); long end = System.nanoTime() + 1_000_000_000L;
            while (!marker.exists() && System.nanoTime() < end) Thread.sleep(5);
            close(owner); starting.join(1500);
            check(!starting.isAlive() && !returnedReady.get(), "concurrent cancellation must end startup without reporting readiness");
            check(!alive(owner) && !marker.exists(), "cancelled startup leaked its child or claim");
        } else if (args[0].equals("missing")) {
            Object owner = owner(socket);
            check(!launch(owner, builder(new File(directory,"missing-executable"),socket),100), "missing ELF must return unavailable");
            check(!alive(owner) && !marker.exists(), "failed exec must not leave an owned claim");
        } else if (args[0].equals("path")) {
            File longSocket = new File(directory,new String(new char[90]).replace('\0','가') + ".sock");
            boolean rejected = false;
            try { builder(executable,longSocket); } catch (java.lang.reflect.InvocationTargetException invalid) {
                rejected = invalid.getCause() instanceof IllegalArgumentException;
            }
            check(rejected, "overlong UTF-8 Unix socket path could be truncated by native server");
            check(!new File(longSocket + ".owner").exists(), "invalid path must not create an ownership marker");
        } else if (args[0].equals("symlink")) {
            File files = new File(directory,"app-files"), outside = new File(directory,"outside");
            files.mkdir(); outside.mkdir();
            Files.createSymbolicLink(new File(files,"wayland").toPath(),outside.toPath());
            Method host = paths.getDeclaredMethod("hostSocket",File.class,String.class); host.setAccessible(true);
            boolean rejected = false;
            try { host.invoke(null,files,"session-42"); } catch (java.lang.reflect.InvocationTargetException invalid) {
                rejected = invalid.getCause() instanceof java.io.IOException;
            }
            check(rejected && outside.list().length == 0, "IPC symlink must not redirect server writes outside app files");
        } else throw new AssertionError("Unknown case");
    }
    static ProcessBuilder uncheckedBuilder(File executable, File socket) {
        try { return builder(executable,socket); } catch (Exception error) { throw new RuntimeException(error); }
    }
}
'''

CHILD = r'''import os, socket, sys, time
assert '--no-fork' in sys.argv, 'native child must remain inside one owned process'
path = next(value.split('=', 1)[1] for value in sys.argv if value.startswith('--socket-path='))
open(path + '.pid', 'w').write(str(os.getpid()))
if os.path.basename(sys.argv[0]) != 'silent-server':
    listener = socket.socket(socket.AF_UNIX)
    listener.bind(path)
    listener.listen()
    sys.stdout.buffer.write(b'a' * 1400000); sys.stdout.flush()
    sys.stderr.buffer.write(b'b' * 1400000); sys.stderr.flush()
    open(path + '.drained', 'w').close()
time.sleep(60)
'''


@unittest.skipUnless((JDK / "bin/javac").is_file() and ANDROID_JAR.is_file(), "host JDK and Android SDK required")
class NativeGraphicsServerTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-native-graphics-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.output = Path(cls.temporary.name)
        harness = cls.output / "NativeGraphicsServerTests.java"; harness.write_text(HARNESS)
        sources = [ROOT / "android/src/dev/loopy/desktop/ProcessOutput.java"]
        for relative, body in BOUNDARIES.items():
            boundary = cls.output / relative; boundary.parent.mkdir(parents=True, exist_ok=True)
            boundary.write_text(body); sources.append(boundary)
        implementation = ROOT / "android/src/dev/loopy/desktop/NativeGraphicsServer.java"
        if implementation.exists(): sources.append(implementation)
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                                 "-Xlint:-options", "-cp", str(ANDROID_JAR), "-d", str(cls.output),
                                 *map(str, sources), str(harness)], text=True, capture_output=True, timeout=30)
        if result.returncode: raise AssertionError(result.stdout + result.stderr)

    def execute(self, case):
        with tempfile.TemporaryDirectory(prefix="lg-", dir="/tmp") as work:
            script = Path(work) / ("ready-server" if case in ("ready", "collision", "identity-approved", "unapproved-start") else "silent-server")
            script.write_text(f"#!{sys.executable}\n" + CHILD); script.chmod(0o700)
            result = subprocess.run([str(JDK / "bin/java"), "-cp", os.pathsep.join((str(self.output),str(ANDROID_JAR))),
                                     "dev.loopy.desktop.NativeGraphicsServerTests", case, work, str(script), str(APPROVED_VIRGL)],
                                    text=True, capture_output=True, timeout=8)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_compositor_and_app_clients_share_the_owned_server(self): self.execute("multi-client")
    def test_exact_packaged_identity_is_cached_until_owned_transport_closes(self): self.execute("identity-approved")
    def test_same_size_changed_native_bytes_cannot_enable_compositor(self): self.execute("identity-mismatch")
    def test_missing_native_bytes_cannot_enable_compositor(self): self.execute("identity-missing")
    def test_leaf_and_parent_symlinks_to_approved_bytes_cannot_enable_compositor(self): self.execute("identity-symlink")
    def test_directory_and_fifo_are_rejected_without_reading(self): self.execute("identity-nonregular")
    def test_native_file_budget_rejects_oversize(self): self.execute("identity-oversize")
    def test_unapproved_server_still_runs_diagnostic_transport(self): self.execute("unapproved-start")

    def test_socket_token_rejects_traversal_and_oversize_names(self): self.execute("token")
    def test_ready_server_drains_bounded_output_and_closes_owned_process(self): self.execute("ready")
    def test_existing_socket_is_preserved_without_starting_a_child(self): self.execute("collision")
    def test_startup_without_socket_times_out_and_collects_child(self): self.execute("timeout")
    def test_close_during_startup_cannot_return_ready_or_leak_process(self): self.execute("cancel")
    def test_failed_exec_releases_only_its_claim(self): self.execute("missing")
    def test_overlong_utf8_socket_path_is_rejected_before_exec(self): self.execute("path")
    def test_symlinked_ipc_parent_cannot_redirect_server_writes(self): self.execute("symlink")


if __name__ == "__main__": unittest.main()
