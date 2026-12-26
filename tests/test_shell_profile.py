"""Profile installation preserves user data and the terminal selects installed zsh."""
from pathlib import Path
import sys
import tempfile
import unittest

LIB = Path(__file__).resolve().parents[1] / 'guest/desktop/usr/local/lib/omaroid'
sys.path.insert(0, str(LIB))
import shell_profile
import desktop_ui


class ShellProfileTests(unittest.TestCase):
    def test_missing_profiles_are_created_once_and_custom_profiles_preserved(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve(); source = root / 'source'; source.mkdir()
            (source / 'zshrc').write_text('fixture'); (source / 'tmux.conf').write_text('fixture')
            home = root / 'home'; shell_profile.install(home, source)
            self.assertEqual((home / '.zshrc').read_text(), 'source /usr/share/omaroid/shell/zshrc\n')
            self.assertEqual((home / '.tmux.conf').read_text(), 'source-file /usr/share/omaroid/shell/tmux.conf\n')
            (home / '.zshrc').write_text('my existing profile\n')
            shell_profile.install(home, source)
            self.assertEqual((home / '.zshrc').read_text(), 'my existing profile\n')
            target = home / '.tmux.conf'; target.unlink(); target.symlink_to(home / 'missing')
            shell_profile.install(home, source); self.assertTrue(target.is_symlink())
            self.assertFalse((home / 'missing').exists())

    def test_upgrade_migrates_only_exact_shipped_profile_stubs(self):
        with tempfile.TemporaryDirectory() as tmp:
            home = Path(tmp).resolve()
            source = home / 'source'
            source.mkdir()
            for name, stub in (('zshrc', b'source /usr/share/loopy/shell/zshrc\n'),
                               ('tmux.conf', b'source-file /usr/share/loopy/shell/tmux.conf\n')):
                with self.subTest(name=name):
                    target = home / ('.' + name)
                    target.write_bytes(stub)
                    shell_profile.install(home, source)
                    self.assertEqual(target.read_bytes(), stub)
                    (source / name).write_bytes(b'profile')
                    shell_profile.install(home, source)
                    self.assertEqual(target.read_bytes(), stub.replace(b'/loopy/', b'/omaroid/'))
                    self.assertEqual(target.stat().st_mode & 0o777, 0o600)
                    inode = target.stat().st_ino
                    shell_profile.install(home, source)
                    self.assertEqual(target.stat().st_ino, inode)
                    custom = stub.replace(b'loopy', b'other')
                    target.write_bytes(custom)
                    shell_profile.install(home, source)
                    self.assertEqual(target.read_bytes(), custom)
                    saved = home / name
                    saved.write_bytes(stub)
                    target.unlink()
                    target.symlink_to(saved)
                    shell_profile.install(home, source)
                    self.assertTrue(target.is_symlink())
                    self.assertEqual(saved.read_bytes(), stub)

    def test_symlink_home_cannot_install_into_a_different_profile(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp).resolve(); target = root / 'target'; target.mkdir()
            link = root / 'link'; link.symlink_to(target)
            with self.assertRaises(ValueError): shell_profile.install(link)
            self.assertEqual(list(target.iterdir()), [])

    def test_desktop_terminal_uses_zsh_login_without_shell_evaluation(self):
        self.assertEqual(desktop_ui.application_command('terminal')[-2:], ['zsh', '-l'])
