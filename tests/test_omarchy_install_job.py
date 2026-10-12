"""Async document install uses the real owned-source JNI/PAX core."""
from compression import zstd
import hashlib
from pathlib import Path
import subprocess
import tarfile
import tempfile
import unittest
from tests import test_arch_tar as tar_tests, test_zstd_stream as stream_tests

ROOT, JDK = stream_tests.ROOT, stream_tests.JDK


class OmarchyInstallJobTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        stream_tests.ZstdStreamTests.setUpClass(); cls.base = stream_tests.ZstdStreamTests.base
        cls.addClassCleanup(stream_tests.ZstdStreamTests.compilation.cleanup)
        files = [ROOT / 'tests/java/OmarchyInstallJobTests.java', ROOT / 'android/src/dev/loopy/desktop/ArchRootfsInstaller.java']
        implementation = ROOT / 'android/src/dev/loopy/desktop/OmarchyInstallJob.java'
        if implementation.is_file(): files.append(implementation)
        result = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-classpath', str(cls.base), '-d', str(cls.base), *map(str, files)], capture_output=True, text=True)
        if result.returncode: raise AssertionError(result.stdout + result.stderr)

    def execute(self, mode):
        image = zstd.compress(tar_tests.ArchTarTests.archive([('usr/bin/tool', b'PUBLIC_TOOL', tarfile.REGTYPE, {})]))
        with tempfile.TemporaryDirectory(prefix='loopy-install-job-') as directory:
            base = Path(directory); archive = base / 'fixture.zst'; archive.write_bytes(image)
            result = subprocess.run([str(JDK / 'bin/java'), '-Djava.library.path=' + str(self.base), '-cp', str(self.base), 'dev.loopy.desktop.OmarchyInstallJobTests', mode, str(archive), str(base / 'files'), hashlib.sha256(image).hexdigest()], capture_output=True, text=True, timeout=25)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS install job ' + mode, result.stdout)

    def test_success_requires_real_archive_install_before_ready(self): self.execute('accept')
    def test_selected_source_open_failure_is_reported_without_native_install(self): self.execute('open')
    def test_digest_failure_cannot_report_ready(self): self.execute('hash')
    def test_cancel_closes_source_rejects_second_job_and_removes_owned_stage(self): self.execute('cancel')
    def test_cancel_cannot_finish_while_provider_close_is_still_running(self): self.execute('cancel-close')


if __name__ == '__main__': unittest.main()
