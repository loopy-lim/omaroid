package dev.loopy.desktop;

import android.content.Context;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONObject;

/** Real interactive zsh startup using the established portable profile path in a new public HOME. */
final class OmarchyPortableProfileFixture {
    static JSONObject verify(Context context, OmarchyRuntimeCatalog catalog, Path directory, String guest) throws Exception {
        Path home = directory.resolve("portable-home"); Files.createDirectory(home);
        String guestHome = guest + "/portable-home";
        // Instrument a public copy of the exact bundled profile at only six
        // phase boundaries. Never trace the user's rc, history or environment.
        Path payload = RuntimeProfile.prepare(context);
        boolean seeded = HomeCompletionCache.seed(home, payload);
        Path profile = payload.resolve(RuntimeProfile.SHELL + "/zshrc");
        String script = Files.readString(profile);
        String[] phases = {"compinit -d \"$HOME/.cache/zsh/zcompdump-$ZSH_VERSION\"",
            "eval \"$(fzf --zsh)\"", "[[ $CLAUDECODE == 1 ]] || eval \"$(zoxide init --cmd cd zsh)\"",
            "source /usr/share/zsh/plugins/zsh-autosuggestions/zsh-autosuggestions.zsh",
            "source /usr/share/loopy/shell/powerlevel10k/powerlevel10k.zsh-theme",
            "source /usr/share/zsh/plugins/zsh-syntax-highlighting/zsh-syntax-highlighting.zsh"};
        for (int index = 0; index < phases.length; index++) {
            if (script.indexOf(phases[index]) < 0 || script.indexOf(phases[index]) != script.lastIndexOf(phases[index]))
                throw new AssertionError("exact single bundled profile phase required: " + index);
            script = script.replace(phases[index], "_loopy_profile_stage start-" + index + "\n"
                + phases[index] + "\n_loopy_profile_stage done-" + index);
        }
        Files.writeString(home.resolve(".zshrc"), "zmodload zsh/datetime\n"
            + "_loopy_profile_stage() { print -r -- \"$1 $EPOCHREALTIME\" >>'" + guestHome + "/stages.txt'; }\n" + script);
        List<String> command = List.of("/usr/bin/env", "HOME=" + guestHome,
            "XDG_CACHE_HOME=" + guestHome + "/.cache", "XDG_STATE_HOME=" + guestHome + "/.local/state",
            "XDG_DATA_HOME=" + guestHome + "/.local/share", "XDG_CONFIG_HOME=" + guestHome + "/.config",
            "/usr/bin/zsh", "-ic", "[[ $EDITOR == nvim ]] && "
            + "[[ ${aliases[vi]} == nvim ]] && "
            + "(( $+functions[_fzf_compgen_path] && $+functions[p10k] )) && print LOOPY_PORTABLE_ZSH_READY");
        long started = android.os.SystemClock.elapsedRealtime(); RuntimeResult result;
        try (RuntimeSession session = new RuntimeSession(context, catalog)) { result = session.run(command, 120000); }
        return new JSONObject().put("exit_code", result.exitCode).put("stdout", result.stdout).put("stderr", result.stderr)
            .put("timed_out", result.timedOut).put("truncated", result.truncated)
            .put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - started)
            .put("profile_entry_point", "/usr/share/loopy/shell/zshrc")
            .put("private_public_home", guestHome).put("actual_user_profile_copied", false)
            .put("targeted_public_profile_copy", true)
            .put("production_completion_seeded", seeded)
            .put("phase_labels", new org.json.JSONArray(List.of("compinit", "fzf", "zoxide", "autosuggestions", "powerlevel10k", "syntax-highlighting")))
            .put("phase_timestamps", Files.isRegularFile(home.resolve("stages.txt")) ? Files.readString(home.resolve("stages.txt")) : "");
    }
    private OmarchyPortableProfileFixture() { }
}
