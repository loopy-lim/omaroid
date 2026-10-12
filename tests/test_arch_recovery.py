"""Actual killed installer processes, cross-process locking and owned cleanup."""
from compression import zstd
import hashlib
from pathlib import Path
import subprocess
import tarfile
import tempfile
import time
import unittest
from tests import test_arch_tar as tar_tests, test_zstd_stream as stream_tests

ROOT, JDK = stream_tests.ROOT, stream_tests.JDK


class ArchRecoveryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        stream_tests.ZstdStreamTests.setUpClass()
        cls.addClassCleanup(stream_tests.ZstdStreamTests.compilation.cleanup)
        cls.base = stream_tests.ZstdStreamTests.base
        result = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-classpath', str(cls.base),
            '-d', str(cls.base), str(ROOT / 'tests/java/ArchRecoveryProbe.java'),
            str(ROOT / 'android/src/dev/loopy/desktop/ArchRootfsInstaller.java')], capture_output=True, text=True)
        if result.returncode: raise AssertionError(result.stdout + result.stderr)

    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='loopy-arch-recovery-')
        self.addCleanup(self.temp.cleanup); self.work = Path(self.temp.name)
        self.files = self.work / 'files'; self.files.mkdir()
        self.home = self.files / 'rootfs-existing/root/.zshrc'
        self.home.parent.mkdir(parents=True); self.home.write_text('KEEP_PUBLIC_HOME')
        self.old = self.files / ('omarchy-rootfs-' + '0' * 64) / 'keep'
        self.old.parent.mkdir(); self.old.write_text('KEEP_PUBLIC_VERSION')
        self.image = self.work / 'public.tar.zst'
        self.image.write_bytes(zstd.compress(tar_tests.ArchTarTests.archive(
            [('usr/bin/tool', b'PUBLIC_TOOL', tarfile.REGTYPE, {})])))
        self.sha = hashlib.sha256(self.image.read_bytes()).hexdigest()

    def command(self, mode):
        return [str(JDK / 'bin/java'), '-Djava.library.path=' + str(self.base), '-cp', str(self.base),
            'dev.loopy.desktop.ArchRecoveryProbe', mode, str(self.image), str(self.files), self.sha]

    def killed_stage(self):
        killed = subprocess.run(self.command('kill'), capture_output=True, text=True, timeout=15)
        self.assertEqual(killed.returncode, 77, killed.stdout + killed.stderr)
        stages = list(self.files.glob('omarchy-staging-*')); self.assertEqual(len(stages), 1)
        self.assertTrue(stages[0].is_dir()); return stages[0]

    def install(self):
        installed = subprocess.run(self.command('install'), capture_output=True, text=True, timeout=15)
        self.assertEqual(installed.returncode, 0, installed.stdout + installed.stderr)
        self.assertIn('PASS actual recovery install', installed.stdout)

    def preserved(self):
        self.assertEqual(self.home.read_text(), 'KEEP_PUBLIC_HOME')
        self.assertEqual(self.old.read_text(), 'KEEP_PUBLIC_VERSION')

    def test_retry_removes_real_killed_worker_stage_without_following_its_links(self):
        # Missing orphan cleanup leaks partial installs; following links destroys HOME.
        stage = self.killed_stage(); (stage / 'home-link').symlink_to(self.home.parent)
        self.install()
        self.assertFalse(stage.exists(), 'real killed worker staging remains after retry')
        self.preserved()

    def test_recovery_waits_for_the_live_installer_process_lock(self):
        # Cleanup outside the file lock deletes an active extraction from another process.
        with subprocess.Popen(self.command('hold'), stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as live:
            retry = None
            try:
                end = time.monotonic() + 10
                while not (self.files / 'public-worker-reading').exists() and time.monotonic() < end:
                    self.assertIsNone(live.poll(), 'holder exited before reaching actual decoder read'); time.sleep(.02)
                self.assertTrue((self.files / 'public-worker-reading').exists())
                stage = next(self.files.glob('omarchy-staging-*'))
                retry = subprocess.Popen(self.command('install'), stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
                time.sleep(.3)
                self.assertIsNone(retry.poll(), 'second installer did not wait for actual process lock')
                self.assertTrue(stage.is_dir(), 'active worker stage removed before lock release')
                live.terminate(); live.communicate(timeout=10)
                output, error = retry.communicate(timeout=15)
                self.assertEqual(retry.returncode, 0, output + error)
                self.assertFalse(stage.exists(), 'dead holder stage remains after lock release and retry')
                self.preserved()
            finally:
                for owned in (retry, live):
                    if owned is not None and owned.poll() is None:
                        owned.kill(); owned.communicate(timeout=10)

    def test_reserved_stage_lookalikes_and_symlink_roots_are_preserved(self):
        # Broad prefix deletion or following root symlinks erases unrelated public files.
        other = self.files / 'omarchy-staging-backup'; other.mkdir(); (other / 'keep').write_text('KEEP_LOOKALIKE')
        link = self.files / 'omarchy-staging-11111111-1111-4111-8111-111111111111'
        link.symlink_to(self.home.parent)
        self.install()
        self.assertTrue(link.is_symlink()); self.assertEqual((other / 'keep').read_text(), 'KEEP_LOOKALIKE')
        self.preserved()

    def test_verified_version_reuse_also_removes_real_killed_worker_stage(self):
        # Returning an existing ready version before cleanup leaks previous killed stages.
        stage = self.killed_stage()
        ready = self.files / ('omarchy-rootfs-' + self.sha)
        tool = ready / 'usr/bin/tool'; tool.parent.mkdir(parents=True); tool.write_bytes(b'PUBLIC_TOOL')
        (ready / '.loopy-ready').write_text(self.sha)
        self.install()
        self.assertFalse(stage.exists(), 'cached version shortcut left interrupted staging')
        self.assertEqual(tool.read_bytes(), b'PUBLIC_TOOL'); self.preserved()


if __name__ == '__main__': unittest.main()
