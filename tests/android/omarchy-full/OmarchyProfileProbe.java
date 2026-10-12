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
import java.security.MessageDigest;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Small separately signed instrumentation; reuses only an explicitly named public test cache. */
public final class OmarchyProfileProbe extends Instrumentation {
    private String probeId, origin;
    private boolean compileCaches, compileCompletion, instrumentPhases, freshCache;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        probeId = arguments.getString("probe_id"); origin = arguments.getString("public_case");
        compileCaches = "true".equals(arguments.getString("compile_profile"));
        compileCompletion = "true".equals(arguments.getString("compile_completion"));
        freshCache = "true".equals(arguments.getString("fresh_cache"));
        instrumentPhases = !"false".equals(arguments.getString("instrument_phases")); start();
    }
    @Override public void onStart() {
        Context context = getTargetContext(); JSONObject report = new JSONObject(); Bundle result = new Bundle();
        try {
            require(context.getPackageName().equals("dev.loopy.desktop.omarchyimagevalidation.full04")
                && Process.myUid() == 10228 && origin.matches("g[0-9a-f]{8}"), "exact owned public fixture");
            report.put("probe_id", probeId).put("app_uid", Process.myUid()).put("pid", Process.myPid())
                .put("selinux", Files.readString(Path.of("/proc/self/attr/current")).trim());
            Path files = context.getFilesDir().toPath(), ipc = files.resolve("wayland");
            String keeper = Files.readString(files.resolve("linux-home/keep-user-profile"));
            require(keeper.equals("KEEP_EXISTING_PUBLIC_PROFILE"), "original public HOME keeper");
            String name = "z" + java.util.UUID.randomUUID().toString().substring(0, 8);
            Path home = ipc.resolve(name); Files.createDirectory(home);
            String guestHome = "/run/loopy/" + name;
            long preparationStarted = SystemClock.elapsedRealtime();
            Path payload = RuntimeProfile.prepare(context);
            Path profile = payload.resolve(RuntimeProfile.SHELL + "/zshrc");
            Path cache;
            if (freshCache) {
                require(HomeCompletionCache.seed(home, payload), "production fresh cache publication");
                require(!HomeCompletionCache.seed(home, payload), "existing prepared cache preserved");
                report.put("production_fresh_cache_seeded", true);
                cache = home.resolve(".cache/zsh/zcompdump-5.9.2");
                report.put("native_no_replace", OmarchyCacheCollisionFixture.verify(home, payload));
            } else {
                cache = ipc.resolve(origin + "/portable-home/.cache/zsh/zcompdump-5.9.2");
                require(Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS) && Files.size(cache) <= 1048576
                    && cache.toRealPath().equals(ipc.toRealPath().resolve(origin + "/portable-home/.cache/zsh/zcompdump-5.9.2")),
                    "bounded regular public completion cache");
                Files.createDirectories(home.resolve(".cache/zsh"));
                Files.write(home.resolve(".cache/zsh/zcompdump-5.9.2"), Files.readAllBytes(cache));
            }
            byte[] bytes = Files.readAllBytes(cache);
            report.put("cache_path", cache.toString()).put("cache_regular", Files.isRegularFile(cache, LinkOption.NOFOLLOW_LINKS))
                .put("canonical_ipc", ipc.toRealPath().toString()).put("canonical_cache", cache.toRealPath().toString());
            report.put("runtime_profile_preparation_ms", SystemClock.elapsedRealtime() - preparationStarted);
            String script = Files.readString(profile);
            String[] phases = {"compinit -d \"$HOME/.cache/zsh/zcompdump-$ZSH_VERSION\"",
                "eval \"$(fzf --zsh)\"", "[[ $CLAUDECODE == 1 ]] || eval \"$(zoxide init --cmd cd zsh)\"",
                "source /usr/share/zsh/plugins/zsh-autosuggestions/zsh-autosuggestions.zsh",
                "source /usr/share/loopy/shell/powerlevel10k/powerlevel10k.zsh-theme",
                "source /usr/share/zsh/plugins/zsh-syntax-highlighting/zsh-syntax-highlighting.zsh"};
            for (int index = 0; index < phases.length; index++) {
                require(script.indexOf(phases[index]) >= 0 && script.indexOf(phases[index]) == script.lastIndexOf(phases[index]),
                    "exact single public profile phase");
                script = script.replace(phases[index], "_loopy_profile_stage start-" + index + "\n"
                    + phases[index] + "\n_loopy_profile_stage done-" + index);
            }
            Files.writeString(home.resolve(".zshrc"), instrumentPhases ? "zmodload zsh/datetime\n"
                + "_loopy_profile_stage() { print -r -- \"$1 $EPOCHREALTIME\" >>'" + guestHome + "/stages.txt'; }\n" + script
                : "source /usr/share/loopy/shell/zshrc\n");
            report.put("private_public_home", guestHome).put("cache_origin", origin)
                .put("cache_sha256", hex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                .put("actual_user_profile_copied", false).put("targeted_profile_instrumentation", instrumentPhases);
            OmarchyRuntimeCatalog catalog = OmarchyRuntimeCatalog.read(context.getAssets().open("omarchy-runtime.properties"));
            if (compileCaches || compileCompletion) {
                progress(context, "compile-public-derived-profile");
                String compile = compileCaches ? "setopt extendedglob; zmodload zsh/files || exit 1; "
                    + "sources=(/usr/share/loopy/shell/**/*.zsh(N.) /usr/share/loopy/shell/**/*.zsh-theme(N.) "
                    + "/usr/share/zsh/plugins/**/*.zsh(N.) /usr/share/loopy/shell/zshrc); "
                    + "for f in $sources; do tmp=$f.$$.zwc; zcompile -R -- $tmp $f && zf_mv -f -- $tmp $f.zwc || exit 1; done; "
                    : "zmodload zsh/files || exit 1; sources=(); ";
                if (compileCompletion) compile += "f=$HOME/.cache/zsh/zcompdump-$ZSH_VERSION; tmp=$f.$$.zwc; "
                    + "zcompile -R -- $tmp $f && zf_mv -f -- $tmp $f.zwc || exit 1; ";
                compile += "print LOOPY_PROFILE_BYTECODE_READY $ZSH_VERSION ${#sources}";
                long started = SystemClock.elapsedRealtime(); RuntimeResult value;
                try (RuntimeSession session = new RuntimeSession(context, catalog)) {
                    value = session.run(List.of("/usr/bin/env", "HOME=" + guestHome, "/usr/bin/zsh", "-fc", compile), 120000);
                }
                report.put("profile_compilation", new JSONObject().put("exit_code", value.exitCode)
                    .put("stdout", value.stdout).put("stderr", value.stderr).put("timed_out", value.timedOut)
                    .put("elapsed_ms", SystemClock.elapsedRealtime() - started)
                    .put("compile_profile", compileCaches).put("compile_completion", compileCompletion)
                    .put("original_source_files_modified", false).put("original_arch_image_modified", false));
                require(value.exitCode == 0 && !value.timedOut && value.stdout.contains("LOOPY_PROFILE_BYTECODE_READY 5.9.2"),
                    "native matched zsh bytecode compilation");
            }
            JSONArray runs = new JSONArray(); boolean withinBudget = true;
            for (int index = 0; index < 2; index++) {
                progress(context, "warm-zsh-" + index);
                List<String> command = List.of("/usr/bin/env", "HOME=" + guestHome,
                    "XDG_CACHE_HOME=" + guestHome + "/.cache", "XDG_STATE_HOME=" + guestHome + "/.local/state",
                    "XDG_DATA_HOME=" + guestHome + "/.local/share", "XDG_CONFIG_HOME=" + guestHome + "/.config",
                    "/usr/bin/zsh", "-ic", "[[ $EDITOR == nvim ]] && [[ ${aliases[vi]} == nvim ]] && "
                    + "(( $+functions[_fzf_compgen_path] && $+functions[p10k] && ${#_comps} > 1000 )) && "
                    + "[[ -n ${_comps[git]} && -n ${_comps[zsh]} ]] && print LOOPY_WARM_ZSH_READY");
                long started = SystemClock.elapsedRealtime(); RuntimeResult value;
                try (RuntimeSession session = new RuntimeSession(context, catalog)) { value = session.run(command, 30000); }
                long elapsed = SystemClock.elapsedRealtime() - started;
                runs.put(new JSONObject().put("exit_code", value.exitCode).put("stdout", value.stdout)
                    .put("stderr", value.stderr).put("timed_out", value.timedOut).put("elapsed_ms", elapsed));
                report.put("runs", runs).put("phase_timestamps", Files.isRegularFile(home.resolve("stages.txt"))
                    ? Files.readString(home.resolve("stages.txt")) : "");
                require(value.exitCode == 0 && !value.timedOut && value.stdout.contains("LOOPY_WARM_ZSH_READY"),
                    "actual warm zsh keeps completion mappings, editor, aliases, fzf and prompt");
                withinBudget &= elapsed <= 5000;
            }
            require(Files.readString(files.resolve("linux-home/keep-user-profile")).equals(keeper), "HOME preserved");
            report.put("functional_status", "passed").put("startup_budget_ms", 5000)
                .put("startup_budget_met", withinBudget).put("performance_accepted_on_y900", false);
            report.put("status", withinBudget ? "passed" : "slow");
        } catch (Throwable error) { try { report.put("status", "failed").put("error", error.toString()); } catch (Exception ignored) { } }
        try {
            report.put("physical_device", false).put("whole_omarchy_runtime", false);
            Files.writeString(context.getFilesDir().toPath().resolve("profile-probe-report.json"), report.toString(2));
        } catch (Throwable error) { result.putString("write_error", error.toString()); }
        result.putString("report", report.toString());
        finish("passed".equals(report.optString("status")) ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
    }
    private void progress(Context context, String state) throws Exception {
        Files.writeString(context.getFilesDir().toPath().resolve("profile-probe-progress.json"),
            new JSONObject().put("probe_id", probeId).put("state", state).toString());
    }
    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder(); for (byte b : bytes) value.append(String.format("%02x", b & 255)); return value.toString();
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
