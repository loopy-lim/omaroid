"""The native prompt keeps the portable command settings and the full presentation remains available."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]


class NativeShellProfileTests(unittest.TestCase):
    def test_first_native_prompt_removes_the_actual_deferred_git_hook_without_errors(self):
        wrapper = (ROOT / 'android/assets/native-shell/wrapper.zsh').read_text()
        git = ROOT / 'guest/desktop/usr/share/loopy/shell/git.zsh'
        # Exercise the real wrapper's dependency ordering and original deferred
        # callback. Other profile tools are outside this minimal failing seam.
        with tempfile.TemporaryDirectory() as directory:
            entry = Path(directory) / 'wrapper.zsh'
            entry.write_text(wrapper.replace('/usr/share/loopy/native-shell/fast.zsh', str(git)))
            result = subprocess.run(['/bin/zsh', '-fic',
                'source "$1"; PROMPT="%~ %# "; for callback in $precmd_functions; do "$callback"; done; '
                '(( ${precmd_functions[(Ie)_defer_async_git_register]:-0} == 0 )) && print FIRST_PROMPT_HOOK_CLEAN',
                'public-native-profile', str(entry)], text=True, capture_output=True, timeout=10,
                env={'PATH': '/usr/bin:/bin', 'HOME': directory, 'ZDOTDIR': directory, 'TERM': 'xterm-256color'})
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr, '')
        self.assertIn('FIRST_PROMPT_HOOK_CLEAN', result.stdout)

    def test_native_profile_retains_the_entire_portable_command_profile(self):
        full = (ROOT / 'guest/desktop/usr/share/loopy/shell/zshrc').read_text()
        native = (ROOT / 'android/assets/native-shell/fast.zsh').read_text()
        prefix = full.split('source /usr/share/zsh/plugins/zsh-autosuggestions/zsh-autosuggestions.zsh', 1)[0]
        self.assertTrue(native.startswith(prefix))
        for name in ('compinit', 'fzf --zsh', 'zoxide init', 'git.plugin.zsh', 'HISTFILE=', 'PNPM_HOME=', 'fnm env'):
            self.assertIn(name, native)

    def test_full_presentation_is_selected_without_evaluating_a_user_command(self):
        wrapper = (ROOT / 'android/assets/native-shell/wrapper.zsh').read_text()
        self.assertIn('source /usr/share/loopy/native-shell/full.zsh', wrapper)
        self.assertIn('source /usr/share/loopy/native-shell/fast.zsh', wrapper)
        self.assertNotIn('eval', wrapper)
