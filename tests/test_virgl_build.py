"""Safety boundaries of the pinned source-only Android VirGL build."""
import hashlib
import importlib.util
import io
from pathlib import Path
import tarfile
import tempfile
import unittest
import shutil
import subprocess


SCRIPT = Path(__file__).resolve().parents[1] / "tools/build_virgl_android.py"


class VirglBuildTests(unittest.TestCase):
    def setUp(self):
        self.assertTrue(SCRIPT.is_file(), "Pinned VirGL source builder is missing")
        spec = importlib.util.spec_from_file_location("virgl_build", SCRIPT)
        self.builder = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(self.builder)
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.work = Path(self.temp.name)

    def test_corrupt_cached_source_is_rejected_before_use(self):
        source = self.work / "source"
        source.write_bytes(b"untrusted changed input")
        with self.assertRaisesRegex(RuntimeError, "SHA-256"):
            self.builder.verified_download("https://invalid.example/source", "0" * 64, source)
        self.assertEqual(source.read_bytes(), b"untrusted changed input")

    def test_local_source_must_match_digest_before_publication(self):
        source = self.work / "source"
        source.write_bytes(b"known source")
        output = self.work / "cache" / "source"
        expected = hashlib.sha256(b"known source").hexdigest()
        self.builder.verified_download(source.as_uri(), expected, output)
        self.assertEqual(output.read_bytes(), b"known source")
        with self.assertRaisesRegex(RuntimeError, "SHA-256"):
            self.builder.verified_download(source.as_uri(), "0" * 64, self.work / "bad")
        self.assertFalse((self.work / "bad").exists())

    def archive(self, name, *, link=None):
        path = self.work / "source.tar.gz"
        with tarfile.open(path, "w:gz") as archive:
            info = tarfile.TarInfo(name)
            if link:
                info.type = tarfile.SYMTYPE
                info.linkname = link
                archive.addfile(info)
            else:
                info.size = 4
                archive.addfile(info, io.BytesIO(b"code"))
        return path

    def test_parent_escape_in_source_archive_never_writes_outside_destination(self):
        with self.assertRaises((RuntimeError, tarfile.FilterError)):
            self.builder.extract_source(self.archive("../escape"), self.work / "sources")
        self.assertFalse((self.work / "escape").exists())

    def test_source_archive_symlink_cannot_target_outside_destination(self):
        with self.assertRaises((RuntimeError, tarfile.FilterError)):
            self.builder.extract_source(self.archive("project/link", link="../../escape"),
                                        self.work / "sources")
        self.assertFalse((self.work / "sources/project/link").exists())

    def test_normal_source_extraction_returns_one_project_directory(self):
        output = self.builder.extract_source(self.archive("project/code.c"), self.work / "sources")
        self.assertEqual(output.name, "project")
        self.assertEqual((output / "code.c").read_bytes(), b"code")

    def test_source_archive_can_preserve_a_link_inside_its_project(self):
        output = self.builder.extract_source(self.archive("project/config", link="code.c"),
                                            self.work / "sources")
        self.assertTrue((output / "config").is_symlink())
        self.assertEqual((output / "config").readlink(), Path("code.c"))

    def test_wrong_abi_or_non_pie_elf_cannot_receive_build_receipt(self):
        elf = bytearray(64)
        elf[:6] = b"\x7fELF\x02\x01"
        elf[16:20] = bytes.fromhex("0300b700")
        path = self.work / "libserver.so"
        path.write_bytes(elf)
        self.builder.check_elf_header(path)
        for field, value in ((16, b"\x02\x00"), (18, b"\x3e\x00"), (4, b"\x01")):
            broken = elf.copy()
            broken[field:field + len(value)] = value
            path.write_bytes(broken)
            with self.assertRaisesRegex(RuntimeError, "ELF"):
                self.builder.check_elf_header(path)

    def test_external_host_dependency_is_rejected(self):
        system = {"libc.so", "libdl.so", "libm.so", "libEGL.so", "libGLESv2.so", "liblog.so"}
        good = " 0x00000001 (NEEDED) Shared library: [libc.so]\n"
        self.assertEqual(self.builder.check_dependencies(good, system), ["libc.so"])
        with self.assertRaisesRegex(RuntimeError, "Unexpected.*libepoxy"):
            self.builder.check_dependencies(good + " (NEEDED) Shared library: [libepoxy.so.0]\n", system)

    def test_build_receipt_requires_both_load_and_relro_alignment(self):
        from tests.elf_fixture import arm64_elf
        self.assertTrue(hasattr(self.builder, 'check_android_binary'), 'helper receipt does not validate RELRO')
        path = self.work / 'server'
        path.write_bytes(arm64_elf(relro_end=28672))
        with self.assertRaisesRegex(ValueError, 'GNU_RELRO'):
            self.builder.check_android_binary(path)
        path.write_bytes(arm64_elf())
        self.assertEqual(self.builder.check_android_binary(path)['relro_ends'], [32768])

    def test_android_keeps_platform_native_crash_reporting(self):
        self.assertTrue(hasattr(self.builder, 'native_crash_reporting'), 'Android replaces native crash reporting')
        source = self.work / 'vtest_server.c'
        source.write_text('static int registered;\nstatic void vtest_server_set_signal_segv(void){registered++;}\n'
                          'int main(void){\n      vtest_server_set_signal_segv();\n'
                          '      vtest_server_set_signal_segv();\nreturn registered;\n}\n')
        self.builder.native_crash_reporting(source)
        for android, expected in ((False, 2), (True, 0)):
            executable = self.work / ('android' if android else 'host')
            command = [shutil.which('cc'), str(source), '-o', str(executable)]
            if android: command.append('-D__ANDROID__')
            subprocess.run(command, check=True, capture_output=True)
            self.assertEqual(subprocess.run([str(executable)]).returncode, expected)

    def test_explicit_candidate_output_is_fresh_and_within_workspace_build(self):
        self.assertTrue(hasattr(self.builder, 'build_directory'), 'isolated candidate output is missing')
        self.builder.ROOT = self.work.resolve()
        self.builder.BUILD = self.work.resolve() / 'build/virgl'
        candidate = self.work.resolve() / 'build/virgl-candidate'
        self.assertEqual(self.builder.build_directory(candidate), candidate)
        candidate.mkdir(parents=True)
        (candidate / 'preserved').write_text('frozen evidence')
        with self.assertRaisesRegex(RuntimeError, 'already exists'):
            self.builder.build_directory(candidate)
        self.assertEqual((candidate / 'preserved').read_text(), 'frozen evidence')
        with self.assertRaisesRegex(RuntimeError, 'workspace build'):
            self.builder.build_directory(self.work / 'outside')
        with self.assertRaisesRegex(RuntimeError, 'workspace build'):
            self.builder.build_directory(self.work / 'build')


if __name__ == "__main__":
    unittest.main()
