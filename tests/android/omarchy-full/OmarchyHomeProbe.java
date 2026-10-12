package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Complete original HOME copy and real guest commands at the owned app UID. */
public final class OmarchyHomeProbe extends Instrumentation {
    private String probeId, createdHomeProbeId;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments); probeId = arguments.getString("probe_id");
        createdHomeProbeId = arguments.getString("created_home_probe_id"); start();
    }
    @Override public void onStart() {
        Context context = getTargetContext(); JSONObject report = new JSONObject(); Bundle result = new Bundle();
        try {
            require(context.getPackageName().equals("dev.loopy.desktop.omarchyimagevalidation.full04")
                && Process.myUid() == 10228, "exact owned app UID");
            report.put("probe_id", probeId).put("app_uid", Process.myUid()).put("pid", Process.myPid())
                .put("selinux", Files.readString(Path.of("/proc/self/attr/current")).trim());
            Path files = context.getFilesDir().toPath(), previous = files.resolve("linux-home"), home = files.resolve("omarchy-home");
            String keeper = Files.readString(previous.resolve("keep-user-profile"));
            boolean existing = Files.exists(home, LinkOption.NOFOLLOW_LINKS);
            require(keeper.equals("KEEP_EXISTING_PUBLIC_PROFILE"), "existing public HOME keeper");
            report.put("home_existed_at_start", existing);
            if (existing) {
                JSONObject prior = new JSONObject(Files.readString(files.resolve("home-probe-report.json")));
                require(createdHomeProbeId != null && createdHomeProbeId.equals(prior.getString("probe_id"))
                    && prior.getString("status").equals("failed")
                    && prior.getString("error").equals("java.lang.AssertionError: original HOME directory differs: .config")
                    && prior.getJSONObject("first_run").getString("stdout").equals("LOOPY_SEPARATE_HOME_READY\n"),
                    "only resume the exact previously created, unmodified owned HOME");
                report.put("created_home_probe_id", createdHomeProbeId);
            } else require(createdHomeProbeId == null, "fresh HOME required for an initial proof");
            String previousShell = optionalDigest(previous.resolve(".zshrc"));
            String previousTmux = optionalDigest(previous.resolve(".tmux.conf"));
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(context.getAssets().open("omarchy-runtime.properties"));
            Path root = ArchRootfsInstaller.installedVersion(files, catalog.spec);
            require(root != null, "complete pinned image ready");
            progress(context, "first-separate-home-and-guest");
            long started = SystemClock.elapsedRealtime(); RuntimeResult first;
            try (RuntimeSession session = RuntimeSession.omarchy(context, catalog)) {
                first = session.run(List.of("/usr/bin/sh", "-c", "test \"$HOME\" = /root && "
                    + "test -f /root/.config/hypr/hyprland.lua && test -f /root/.config/nvim/init.lua && "
                    + "test \"$(cat /mnt/previous-home/keep-user-profile)\" = KEEP_EXISTING_PUBLIC_PROFILE && "
                    + "getent passwd \"$(id -u)\" >/dev/null && printf 'LOOPY_SEPARATE_HOME_READY\\n'"), 120000);
            }
            report.put("first_run", observed(first, SystemClock.elapsedRealtime() - started));
            require(first.exitCode == 0 && !first.timedOut && first.stdout.contains("LOOPY_SEPARATE_HOME_READY"),
                "real selected guest HOME and previous work mount");
            progress(context, "verify-complete-original-template");
            JSONObject inventory;
            try (java.io.InputStream input = context.getAssets().open("home-template.json")) {
                inventory = new JSONObject(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            int regular = 0, links = 0, directories = 0; long bytes = 0;
            java.util.Iterator<String> names = inventory.keys();
            while (names.hasNext()) {
                String name = names.next();
                JSONObject item = inventory.getJSONObject(name); Path target = home.resolve(name);
                String kind = item.getString("kind");
                if (kind.equals("file")) {
                    require(Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                        && Files.size(target) == item.getLong("size") && digest(target).equals(item.getString("sha256")),
                        "original HOME file differs: " + name);
                    regular++; bytes += item.getLong("size");
                } else if (kind.equals("symlink")) {
                    require(Files.isSymbolicLink(target) && Files.readSymbolicLink(target).toString().equals(item.getString("link")),
                        "original HOME link differs: " + name); links++;
                } else {
                    require(kind.equals("directory") && Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS),
                        "original HOME directory differs: " + name); directories++;
                }
            }
            require(previousShell == null ? Files.readString(home.resolve(".zshrc")).equals("source /usr/share/loopy/shell/zshrc\n")
                : digest(home.resolve(".zshrc")).equals(previousShell), "existing or default shell settings");
            require(previousTmux == null ? Files.readString(home.resolve(".tmux.conf")).equals("source-file /usr/share/loopy/shell/tmux.conf\n")
                : digest(home.resolve(".tmux.conf")).equals(previousTmux), "existing or default tmux settings");
            report.put("previous_shell_copied", previousShell != null).put("previous_tmux_copied", previousTmux != null)
                .put("actual_user_profile_imported", false);
            report.put("original_template", new JSONObject().put("entries", inventory.length()).put("regular_files", regular)
                .put("links", links).put("directories", directories).put("regular_bytes", bytes).put("all_file_hashes_match", true));
            Path stage = Files.createDirectory(files.resolve(".omarchy-home-init-" + java.util.UUID.randomUUID()));
            Path marker = stage.resolve("owned-public-marker"); Files.writeString(marker, "KEEP_COLLISION_STAGE");
            try {
                require(!HomeFilePublisher.publish(stage, home) && Files.readString(marker).equals("KEEP_COLLISION_STAGE"),
                    "Android kernel no-replace directory collision");
            } finally { Files.delete(marker); Files.delete(stage); }
            report.put("native_directory_collision_preserved", true);
            Files.writeString(home.resolve(".zshrc"), "\n# OWNED_OMARCHY_HOME_RESTART_CHECK\n", StandardOpenOption.APPEND);
            Files.writeString(home.resolve(".config/hypr/hyprland.lua"), "\n-- OWNED_OMARCHY_HOME_RESTART_CHECK\n", StandardOpenOption.APPEND);
            String shell = digest(home.resolve(".zshrc")), config = digest(home.resolve(".config/hypr/hyprland.lua"));
            JSONArray runs = new JSONArray();
            for (int index = 0; index < 2; index++) {
                progress(context, "selected-original-shell-" + index); started = SystemClock.elapsedRealtime(); RuntimeResult value;
                try (RuntimeSession session = RuntimeSession.omarchy(context, catalog)) {
                    value = session.run(List.of("/usr/bin/zsh", "-ic", "[[ $EDITOR == nvim ]] && [[ ${aliases[vi]} == nvim ]] && "
                        + "(( $+functions[_fzf_compgen_path] && $+functions[p10k] && ${#_comps} > 1000 )) && "
                        + "[[ -n ${_comps[git]} ]] && print LOOPY_SEPARATE_ZSH_READY"), 30000);
                }
                runs.put(observed(value, SystemClock.elapsedRealtime() - started)); report.put("shell_runs", runs);
                require(value.exitCode == 0 && !value.timedOut && value.stdout.contains("LOOPY_SEPARATE_ZSH_READY"),
                    "real selected zsh keeps editor, aliases, fzf, prompt and completions");
            }
            require(digest(home.resolve(".zshrc")).equals(shell) && digest(home.resolve(".config/hypr/hyprland.lua")).equals(config),
                "restart preserves new user edits");
            require(Files.readString(previous.resolve("keep-user-profile")).equals(keeper)
                && java.util.Objects.equals(optionalDigest(previous.resolve(".zshrc")), previousShell)
                && java.util.Objects.equals(optionalDigest(previous.resolve(".tmux.conf")), previousTmux),
                "previous HOME unchanged");
            report.put("separate_home", home.toString()).put("previous_home_preserved", true).put("new_user_edits_preserved", true)
                .put("status", "passed");
        } catch (Throwable error) { try { report.put("status", "failed").put("error", error.toString()); } catch (Exception ignored) { } }
        try {
            report.put("physical_device", false).put("whole_omarchy_runtime", false).put("production_ui_activation", false);
            Files.writeString(context.getFilesDir().toPath().resolve("home-probe-report.json"), report.toString(2));
        } catch (Throwable error) { result.putString("write_error", error.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private static JSONObject observed(RuntimeResult value, long ms) throws Exception {
        return new JSONObject().put("exit_code", value.exitCode).put("stdout", value.stdout).put("stderr", value.stderr)
            .put("timed_out", value.timedOut).put("truncated", value.truncated).put("elapsed_ms", ms);
    }
    private void progress(Context context, String state) throws Exception {
        Files.writeString(context.getFilesDir().toPath().resolve("home-probe-progress.json"),
            new JSONObject().put("probe_id", probeId).put("state", state).toString());
    }
    private static String digest(Path path) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (java.io.InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536]; int count; while ((count = input.read(buffer)) != -1) hash.update(buffer, 0, count);
        }
        StringBuilder value = new StringBuilder(); for (byte b : hash.digest()) value.append(String.format("%02x", b & 255));
        return value.toString();
    }
    private static String optionalDigest(Path path) throws Exception {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? digest(path) : null;
    }
    private static void require(boolean value, String reason) { if (!value) throw new AssertionError(reason); }
}
