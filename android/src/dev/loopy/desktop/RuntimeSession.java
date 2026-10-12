package dev.loopy.desktop;

import android.content.Context;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** One owned PRoot process at a time. No shell, root or global process kill on host. */
public final class RuntimeSession implements RuntimeBackend {
    private final Context context;
    private final OmarchyRuntimeCatalog archCatalog;
    private final boolean separateOmarchyHome;
    private final Object state = new Object();
    private final Object preparation = new Object();
    private PreparedRuntime prepared;
    private Process active;
    private boolean closed;

    public RuntimeSession(Context context) {
        this(context, null, false);
    }

    /** Explicit pinned Arch session; the existing default and user HOME remain unchanged. */
    public RuntimeSession(Context context, OmarchyRuntimeCatalog catalog) {
        this(context, java.util.Objects.requireNonNull(catalog, "trusted Arch runtime catalog"), false);
    }

    /** Original Omarchy provisioning may change its own HOME; previous work stays accessible. */
    public static RuntimeSession omarchy(Context context, OmarchyRuntimeCatalog catalog) {
        return new RuntimeSession(context, java.util.Objects.requireNonNull(catalog, "trusted Arch runtime catalog"), true);
    }

    private RuntimeSession(Context context, OmarchyRuntimeCatalog catalog, boolean separateHome) {
        this.context = context.getApplicationContext();
        archCatalog = catalog;
        separateOmarchyHome = separateHome;
    }

    public RuntimeResult run(List<String> command, long timeoutMs) throws Exception {
        return execute(command, timeoutMs, false);
    }

    @Override public RuntimeResult runPersistent(List<String> command) throws Exception {
        return execute(command, 0, true);
    }

    /** Complete filesystem/native preflight without starting a guest or ending another session. */
    public Path prepare() throws Exception {
        synchronized (preparation) {
            synchronized (state) {
                if (closed) throw new IllegalStateException("runtime session closed");
                if (prepared != null) return prepared.root;
            }
            PreparedRuntime candidate = prepareRuntime();
            synchronized (state) {
                if (closed) throw new IllegalStateException("runtime session closed during preparation");
                prepared = candidate;
                return prepared.root;
            }
        }
    }

    private PreparedRuntime prepareRuntime() throws Exception {
        Path root = archCatalog == null ? RootfsInstaller.install(context)
            : ArchRootfsInstaller.installedVersion(context.getFilesDir().toPath(), archCatalog.spec);
        if (root == null) throw new java.io.IOException("Install the pinned Omarchy runtime before starting its session");
        Path files = context.getFilesDir().toPath();
        Path home = separateOmarchyHome ? OmarchyHome.initialize(files, root) : HomeDirectory.directory(context,root);
        Path ipc = files.resolve("wayland");
        Path temp = files.resolve("proot-tmp");
        Path shared = SharedFilesProvider.directory(context).toPath();
        Files.createDirectories(ipc);
        Files.createDirectories(temp);
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        File proot = new File(nativeDir, "libproot.so");
        File loader = new File(nativeDir, "libproot_loader.so");
        File supervisor = new File(nativeDir, "libloopy_runtime.so");
        if (!proot.canExecute() || !loader.canExecute() || !supervisor.canExecute()) {
            throw new java.io.IOException("APK native runtime executables missing");
        }
        List<String> arguments = new ArrayList<>();
        // Keep the kernel UID: Firefox and D-Bus compare it with socket/statx owners.
        // PRoot's fake root identity disagrees with Android-owned runtime files.
        java.util.Collections.addAll(arguments, supervisor.toString(), proot.toString(), "-r", root.toString(), "-L",
            "--link2symlink", "--kill-on-exit", "-w", "/root", "--bind=/dev", "--bind=/proc",
            "--bind=" + root.resolve("tmp") + ":/dev/shm", "--bind=" + ipc + ":/run/loopy",
            "--bind=" + shared + ":/mnt/shared",
            "--bind=" + home + ":/root");
        Path previousHome = files.resolve("linux-home");
        if (separateOmarchyHome && Files.isDirectory(previousHome, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            arguments.add("--bind=" + previousHome + ":/mnt/previous-home");
        Path resolver = RuntimeDns.prepare(context,root);
        if (resolver != null) arguments.add("--bind=" + resolver + ":/etc/resolv.conf");
        Path profile;
        if (archCatalog != null) {
            Path trust = RuntimeTrust.prepare(context, root);
            if (trust != null) arguments.add("--bind=" + trust + ":/" + RuntimeTrust.GUEST);
            RuntimeIdentity.Tables identity = RuntimeIdentity.prepare(context, root);
            arguments.add("--bind=" + identity.passwd + ":/etc/passwd");
            arguments.add("--bind=" + identity.group + ":/etc/group");
            Path kernelVersion = RuntimeKernelInfo.prepare(context);
            if (kernelVersion != null) arguments.add("--bind=" + kernelVersion + ":/proc/version");
            profile = RuntimeProfile.prepare(context);
            HomeCompletionCache.seed(home, profile);
        } else {
            profile = RuntimeProfile.prepareAlpine(context);
            HomeCompletionCache.seed(home, profile, "alpine", "5.9");
        }
        arguments.add("--bind=" + profile.resolve(RuntimeProfile.SHELL) + ":/" + RuntimeProfile.SHELL);
        arguments.add("--bind=" + profile.resolve(RuntimeProfile.PLUGINS) + ":/" + RuntimeProfile.PLUGINS);
        Path nativeShell = NativeShellProfile.prepare(context, profile);
        arguments.add("--bind=" + nativeShell + ":" + NativeShellProfile.GUEST);
        arguments.add("--bind=" + nativeShell.resolve("wrapper.zsh") + ":/" + RuntimeProfile.SHELL + "/zshrc");
        arguments.add("--bind=" + nativeShell.resolve("no-bytecode") + ":/" + RuntimeProfile.SHELL + "/zshrc.zwc");
        if (separateOmarchyHome) {
            Path remote = RemoteClientRuntime.prepare(context, root);
            arguments.add("--bind=" + remote + ":/loopy-remote-client");
            arguments.add("--bind=" + remote.resolve("loopy-remmina") + ":/usr/lib/remmina");
            arguments.add("--bind=" + remote.resolve("usr/share/remmina") + ":/usr/share/remmina");
            arguments.add("--bind=" + OmarchyNativeUpdate.prepare(context, root) + ":/usr/bin/Hyprland");
            arguments.add("--bind=" + OmarchyNativeUpdate.prepareWatchdog(context, root) + ":/usr/bin/start-hyprland");
            arguments.add("--bind=" + OmarchyNativeUpdate.prepareToolkit(context, root) + ":" + OmarchyNativeUpdate.TOOLKIT_GUEST);
            arguments.add("--bind=" + OmarchyNativeUpdate.prepareAquamarine(context, root) + ":" + OmarchyNativeUpdate.AQUAMARINE_GUEST);
            Path bridge = OmarchySessionBridge.prepare(context, root);
            arguments.add("--bind=" + bridge + ":" + OmarchySessionBridge.GUEST);
            arguments.add("--bind=" + bridge.resolve("omarchy-launch-shell") + ":/usr/share/omarchy/bin/omarchy-launch-shell");
            arguments.add("--bind=" + bridge.resolve("shell.qml") + ":/usr/share/omarchy/shell/shell.qml");
            arguments.add("--bind=" + bridge.resolve("Menu.qml") + ":/usr/share/omarchy/shell/plugins/menu/Menu.qml");
            arguments.add("--bind=" + bridge.resolve("NetworkPanel.qml") + ":/usr/share/omarchy/shell/plugins/panels/network/Panel.qml");
            OmarchyAppLaunchFiles.addBinds(context, bridge, arguments);
            OmarchyFirstRun.addBinds(bridge, arguments);
        }
        java.util.Collections.addAll(arguments,
            "/usr/bin/env", "-i", "HOME=/root", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "TERM=xterm-256color", "LANG=C.UTF-8", "TMPDIR=/tmp", "XDG_RUNTIME_DIR=/run/loopy", "WAYLAND_DISPLAY=wayland-0");
        Map<String, String> environment = new java.util.HashMap<>();
        environment.put("PROOT_LOADER", loader.toString());
        environment.put("PROOT_TMP_DIR", temp.toString());
        RuntimeAcceleration.configure(environment, android.os.Build.FINGERPRINT);
        return new PreparedRuntime(root, arguments, environment);
    }

    private RuntimeResult execute(List<String> command, long timeoutMs, boolean persistent) throws Exception {
        if (command.isEmpty() || !command.get(0).startsWith("/") || (!persistent && timeoutMs <= 0)) {
            throw new IllegalArgumentException("absolute guest executable and positive timeout required");
        }
        prepare();
        Process process;
        synchronized (state) {
            if (closed) throw new IllegalStateException("runtime session closed");
            if (active != null) throw new IllegalStateException("runtime session already running");
            List<String> arguments = new ArrayList<>(prepared.arguments);
            arguments.addAll(command);
            ProcessBuilder builder = new ProcessBuilder(arguments);
            builder.environment().clear();
            builder.environment().putAll(prepared.environment);
            process = builder.start();
            active = process;
        }
        ExecutorService readers = Executors.newFixedThreadPool(2);
        Future<ProcessOutput> stdout = readers.submit(new ProcessOutput(process.getInputStream()));
        Future<ProcessOutput> stderr = readers.submit(new ProcessOutput(process.getErrorStream()));
        boolean timedOut = false;
        try {
            process.getOutputStream().close();
            if (persistent) process.waitFor();
            else if (!process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                timedOut = true;
                terminate(process);
            }
            ProcessOutput out = stdout.get(3, TimeUnit.SECONDS);
            ProcessOutput err = stderr.get(3, TimeUnit.SECONDS);
            boolean cancelled;
            synchronized (state) { cancelled = closed; }
            if (!timedOut && !cancelled) {
                if (out.error != null) throw out.error;
                if (err.error != null) throw err.error;
            }
            return new RuntimeResult(process.exitValue(), out.text, err.text, timedOut, out.truncated || err.truncated);
        } finally {
            if (process.isAlive()) terminate(process);
            process.getInputStream().close();
            process.getErrorStream().close();
            readers.shutdownNow();
            synchronized (state) { if (active == process) active = null; }
        }
    }

    private static final class PreparedRuntime {
        final Path root;
        final List<String> arguments;
        final Map<String, String> environment;
        PreparedRuntime(Path root, List<String> arguments, Map<String, String> environment) {
            this.root = root;
            this.arguments = java.util.Collections.unmodifiableList(new ArrayList<>(arguments));
            this.environment = java.util.Collections.unmodifiableMap(new java.util.HashMap<>(environment));
        }
    }

    private static void terminate(Process process) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly();
            if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) throw new IllegalStateException("owned PRoot did not exit");
        }
    }

    @Override public void close() {
        Process process;
        synchronized (state) { closed = true; process = active; }
        if (process != null) {
            try { terminate(process); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
    }
}
