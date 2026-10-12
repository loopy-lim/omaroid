"""Exercise build failures and actual APK contents without using a device."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile
from tests.elf_fixture import arm64_elf


ROOT = Path(__file__).resolve().parents[1]
SCRIPT = ROOT / "tools/build_android.py"
SDK = Path.home() / "Library/Android/sdk"
JDK = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
sys.path.insert(0, str(ROOT / "tools"))
from runtime_supervisor_inputs import SOURCES as SUPERVISOR_SOURCES, ARTIFACT as SUPERVISOR_ARTIFACT, RECEIPT as SUPERVISOR_RECEIPT


class AndroidBuildTests(unittest.TestCase):
    def invoke(self, *args, env=None):
        clean_env = dict(os.environ)
        clean_env.pop("JAVA_HOME", None)
        clean_env.pop("ANDROID_SDK_ROOT", None)
        clean_env.pop("ANDROID_HOME", None)
        clean_env.update(env or {})
        return subprocess.run([sys.executable, str(SCRIPT), *map(str, args)],
                              env=clean_env, text=True, capture_output=True)

    def test_explicit_bad_java_home_is_not_silently_ignored(self):
        result = self.invoke("--check-tools", env={"JAVA_HOME": "/missing/loopy-jdk"})
        self.assertEqual(result.returncode, 2)
        self.assertIn("JAVA_HOME", result.stderr)
        self.assertIn("JDK", result.stderr)

    def test_sdk_missing_platform_has_a_specific_tool_error(self):
        with tempfile.TemporaryDirectory() as temp:
            result = self.invoke("--sdk", temp, "--check-tools")
        self.assertEqual(result.returncode, 2)
        self.assertIn("android-36/android.jar", result.stderr)
        self.assertIn("SDK", result.stderr)

    def test_missing_inputs_are_reported_before_running_compilers(self):
        with tempfile.TemporaryDirectory() as temp:
            result = self.invoke("--project-root", temp, "--check-inputs")
        self.assertEqual(result.returncode, 2)
        self.assertIn("Missing build input", result.stderr)
        self.assertIn("AndroidManifest.xml", result.stderr)
        self.assertIn("rootfs.tar.gz", result.stderr)

    def test_explicit_matched_cache_candidate_preserves_an_invalid_canonical_receipt(self):
        from tools.cache_files_inputs import CACHE_SOURCES, digest
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp); self.make_project(project)
            for name in CACHE_SOURCES:
                target = project / name; target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes((ROOT / name).read_bytes())
            candidate = project / 'build/cache-files-watchdog-test/libloopy_files.so'
            candidate.parent.mkdir(parents=True); candidate.write_bytes(arm64_elf())
            record = {'schema': 1, 'ndk': '27.1.12297006', 'min_sdk': 28,
                      'sha256': digest(candidate), 'bytes': candidate.stat().st_size,
                      'inputs': {name: digest(project / name) for name in CACHE_SOURCES}}
            candidate.with_suffix('.receipt.json').write_text(json.dumps(record))
            released = project / 'build/native/arm64-v8a/libloopy_files.so'
            released.parent.mkdir(parents=True); released.write_bytes(arm64_elf())
            released.with_suffix('.receipt.json').write_text('FROZEN_RELEASE_RECEIPT')
            selected = self.invoke('--project-root', project, '--cache-files-candidate',
                                   'build/cache-files-watchdog-test', '--check-inputs')
            self.assertEqual(selected.returncode, 0, selected.stdout + selected.stderr)
            self.assertEqual(released.with_suffix('.receipt.json').read_text(), 'FROZEN_RELEASE_RECEIPT')
            missing = self.invoke('--project-root', project, '--cache-files-candidate',
                                  'build/cache-files-missing', '--check-inputs')
            self.assertEqual(missing.returncode, 2)
            self.assertIn('JNI is missing', missing.stderr)

    def test_approved_virgl_candidate_is_selected_and_its_verifier_is_retained(self):
        candidate = 'build/virgl-context-isolation-20261008-02'
        selected = self.invoke('--project-root', ROOT, '--cache-files-candidate',
                               'build/cache-files-watchdog-20261008-02',
                               '--virgl-candidate', candidate, '--check-inputs')
        self.assertEqual(selected.returncode, 0, selected.stdout + selected.stderr)
        code = f'''import sys
from pathlib import Path
sys.path.insert(0,{str(ROOT / 'tools')!r})
import build_android as builder
root=Path({str(ROOT)!r})
inputs=builder.require_inputs(root,None,'build/cache-files-watchdog-20261008-02',{candidate!r})
assert inputs['virgl_candidate']=={candidate!r}
assert inputs['virgl_input_verifier']=='tools/virgl_context_inputs.py'
assert root/{candidate!r}/'arm64-v8a/libvirgl_server.so' in inputs['native']
assert root/'build/virgl/arm64-v8a/libvirgl_server.so' not in inputs['native']
assert root/'tools/virgl_context_inputs.py' in inputs['inputs']
'''
        result = subprocess.run([sys.executable, '-c', code], text=True, capture_output=True, timeout=60)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        rejected = self.invoke('--project-root', ROOT, '--cache-files-candidate',
                               'build/cache-files-watchdog-20261008-02', '--virgl-candidate',
                               'build/virgl-context-isolation-20261008-01', '--check-inputs')
        self.assertEqual(rejected.returncode, 2)
        self.assertIn('Exact approved', rejected.stderr)

    def test_host_python_bytecode_cannot_be_packaged_as_an_android_asset(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp); self.make_project(project)
            cache = project / "android/assets/omarchy-bridge/__pycache__/probe.cpython-314.pyc"
            cache.parent.mkdir(parents=True); cache.write_bytes(b"host-only-bytecode")
            result = self.invoke("--project-root", project, "--check-inputs")
        self.assertEqual(result.returncode, 2)
        self.assertIn("bytecode", result.stderr)

    def test_native_extraction_must_be_enabled_for_executable_proot(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            self.make_project(project)
            manifest = project / "android/AndroidManifest.xml"
            manifest.write_text(manifest.read_text().replace('extractNativeLibs="true"',
                                                            'extractNativeLibs="false"'))
            result = self.invoke("--project-root", project, "--check-inputs")
        self.assertEqual(result.returncode, 2)
        self.assertIn("extractNativeLibs", result.stderr)

    def test_configured_rootfs_must_exist_and_stay_inside_project(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            self.make_project(project)
            missing = self.invoke("--project-root", project, "--rootfs", "build/guest/missing.tar.gz",
                                  "--check-inputs")
            self.assertEqual(missing.returncode, 2)
            self.assertIn("Missing build input", missing.stderr)
            self.assertIn("build/guest/missing.tar.gz", missing.stderr)
            outside = self.invoke("--project-root", project, "--rootfs", "/private/tmp/other-rootfs.tar.gz",
                                  "--check-inputs")
            self.assertEqual(outside.returncode, 2)
            self.assertIn("inside project", outside.stderr)

    def test_build_entrypoint_builds_supervisor_before_forwarding_arguments(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            (project / "dev").mkdir()
            (project / "tools").mkdir()
            entrypoint = project / "dev/build"
            entrypoint.write_bytes((ROOT / "dev/build").read_bytes())
            entrypoint.chmod(0o755)
            (project / "tools/build_runtime_supervisor.py").write_text('''from pathlib import Path
root = Path(__file__).resolve().parents[1]
native = root / 'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so'
native.parent.mkdir(parents=True)
native.write_bytes(b'supervisor')
''')
            (project / "tools/build_android.py").write_text('''import json, sys
from pathlib import Path
root = Path(__file__).resolve().parents[1]
assert (root / 'build/runtime-supervisor/arm64-v8a/libloopy_runtime.so').read_bytes() == b'supervisor'
print(json.dumps(sys.argv[1:]))
''')
            result = subprocess.run([str(entrypoint), "--rootfs", "build/guest/rootfs.tar.gz"],
                                    capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout), ["--rootfs", "build/guest/rootfs.tar.gz"])

    def test_four_kib_native_input_is_rejected_before_compilation(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            self.make_project(project)
            native = project / "build/native/arm64-v8a/libloopy_wayland.so"
            native.parent.mkdir(parents=True)
            native.write_bytes(arm64_elf(alignment=4096))
            result = self.invoke("--project-root", project, "--check-inputs")
            self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
            self.assertIn("16KiB", result.stderr)
            self.assertIn("libloopy_wayland.so", result.stderr)

    @unittest.skipUnless((SDK / "platforms/android-36/android.jar").is_file()
                         and (JDK / "bin/javac").is_file(), "installed Android SDK/JDK required")
    def test_source_matched_zstandard_library_and_bsd_license_are_packaged_together(self):
        from tests.test_zstd_android import ZstdInputsTests
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp); self.make_project(project)
            fixture = ZstdInputsTests(); fixture.root = project
            decoder, decoder_receipt, record = fixture.fixture()
            # Both source-bound bundles must share the actual verifier bytes.
            verifier = project / "tools/android_elf.py"
            verifier.write_bytes((ROOT / "tools/android_elf.py").read_bytes())
            record["inputs"]["tools/android_elf.py"] = hashlib.sha256(verifier.read_bytes()).hexdigest()
            decoder_receipt.write_text(json.dumps(record))
            result = self.invoke("--project-root", project, "--sdk", SDK, "--jdk", JDK)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            with zipfile.ZipFile(project / "build/loopy-desktop-debug.apk") as apk:
                self.assertIn("lib/arm64-v8a/libloopy_zstd.so", apk.namelist())
                self.assertEqual(apk.read("lib/arm64-v8a/libloopy_zstd.so"), decoder.read_bytes())
                self.assertEqual(apk.read("assets/ZSTD-LICENSE.txt"), b"BSD fixture")

    @unittest.skipUnless((SDK / "platforms/android-36/android.jar").is_file()
                         and (JDK / "bin/javac").is_file(), "installed Android SDK/JDK required")
    def test_input_changed_during_compilation_cannot_receive_a_false_receipt(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            self.make_project(project)
            jdk = project / "mutating-jdk"
            (jdk / "bin").mkdir(parents=True)
            for tool in ("java", "keytool"):
                (jdk / "bin" / tool).symlink_to(JDK / "bin" / tool)
            source = project / "android/src/dev/loopy/fixture/MainActivity.java"
            javac = jdk / "bin/javac"
            javac.write_text(f'''#!{sys.executable}
import pathlib, subprocess, sys
result = subprocess.run([{str(JDK / 'bin/javac')!r}, *sys.argv[1:]])
if result.returncode == 0 and '-version' not in sys.argv:
    source = pathlib.Path({str(source)!r})
    source.write_text(source.read_text() + '\\n// changed after compilation\\n')
sys.exit(result.returncode)
''')
            javac.chmod(0o755)
            result = self.invoke("--project-root", project, "--sdk", SDK, "--jdk", jdk)
            self.assertEqual(result.returncode, 2, result.stdout + result.stderr)
            self.assertIn("input changed during build", result.stderr.lower())
            self.assertFalse((project / "build/build-receipt.json").exists())
            self.assertFalse((project / "build/loopy-desktop-debug.apk").exists())

    @unittest.skipUnless((SDK / "platforms/android-36/android.jar").is_file()
                         and (JDK / "bin/javac").is_file(), "installed Android SDK/JDK required")
    def test_real_sdk_build_packages_runtime_notice_and_optional_jni(self):
        with tempfile.TemporaryDirectory() as temp:
            project = Path(temp)
            self.make_project(project)
            guest = project / "build/guest/rootfs.tar.gz"
            guest.parent.mkdir(parents=True)
            guest.write_bytes(b"guest-rootfs-fixture")
            result = self.invoke("--project-root", project, "--sdk", SDK, "--jdk", JDK)
            self.assertEqual(result.returncode, 0, result.stderr)
            apk = project / "build/loopy-desktop-debug.apk"
            with zipfile.ZipFile(apk) as archive:
                self.assertEqual(archive.read("assets/rootfs.tar.gz"), b"rootfs-fixture")
                self.assertEqual(archive.read("assets/THIRD_PARTY_NOTICE.md"), b"fixture license\n")
                for name in ("SHIZUKU-MIT-LICENSE.txt", "ANNOTATION-APACHE-LICENSE.txt"):
                    self.assertEqual(archive.read("assets/" + name),
                                     (ROOT / "third_party/shizuku" / name).read_bytes())
                self.assertIn(b"AndroidX annotation 1.3.0", archive.read("assets/SHIZUKU-NOTICE.txt"))
                self.assertEqual(archive.read("lib/arm64-v8a/libproot.so"), arm64_elf(b"proot-fixture"))
                self.assertEqual(archive.read("lib/arm64-v8a/libproot_loader.so"), arm64_elf(b"loader-fixture"))
                self.assertIn("classes.dex", archive.namelist())
                self.assertNotIn("lib/arm64-v8a/libloopy_wayland.so", archive.namelist())
                self.assertEqual(archive.read("lib/arm64-v8a/libloopy_runtime.so"),
                                 (ROOT / SUPERVISOR_ARTIFACT).read_bytes())
                self.assertNotIn("assets/terminal.lock.json", archive.namelist())
            self.assertFalse((project / "build/loopy-desktop-test.apk").exists())
            initial_receipt = json.loads((project / "build/build-receipt.json").read_text())
            self.assertEqual(initial_receipt["rootfs"], "build/desktop/rootfs.tar.gz")
            self.assertEqual(initial_receipt["inputs"][SUPERVISOR_ARTIFACT],
                             hashlib.sha256((ROOT / SUPERVISOR_ARTIFACT).read_bytes()).hexdigest())
            self.assertIn(SUPERVISOR_RECEIPT, initial_receipt["inputs"])
            for omitted in ("build/native/arm64-v8a/libloopy_runtime.so", "third_party/terminal.lock.json",
                            "build/guest/rootfs.tar.gz"):
                self.assertNotIn(omitted, initial_receipt["inputs"])
            native = project / "build/native/arm64-v8a/libloopy_wayland.so"
            native.parent.mkdir(parents=True)
            native.write_bytes(arm64_elf(b"jni-fixture"))
            # This is a packaging fixture, with explicit matching input provenance.
            # Actual Android ELF/source drift is covered by test_wayland_host_inputs.
            native_sources = ["native/wayland-host/Cargo.toml", "native/wayland-host/Cargo.lock",
                              "native/wayland-host/build.rs", "native/wayland-host/src/lib.rs",
                              "tools/build_native.py", "tools/android_elf.py"]
            source_hashes = {}
            for name in native_sources:
                fixture = project / name; fixture.parent.mkdir(parents=True, exist_ok=True)
                if not fixture.exists(): fixture.write_bytes(b"public packaging source fixture\n")
                source_hashes[name] = hashlib.sha256(fixture.read_bytes()).hexdigest()
            (project / "tools/wayland_host_inputs.py").write_bytes(b"public packaging gate fixture\n")
            native.with_suffix(".receipt.json").write_text(json.dumps({
                "target": "aarch64-linux-android", "min_sdk": 28, "ndk": "27.1.12297006",
                "sha256": hashlib.sha256(native.read_bytes()).hexdigest(), "sources_sha256": source_hashes}))
            # A legacy unreceipted output cannot replace the mandatory selected supervisor.
            (native.parent / "libloopy_runtime.so").write_bytes(arm64_elf(b"supervisor-fixture"))
            terminal_lock = project / "third_party/terminal.lock.json"
            terminal_lock.write_bytes(b'{"terminal":"fixture"}\n')
            self.make_instrumentation(project)
            result = self.invoke("--project-root", project, "--sdk", SDK, "--jdk", JDK,
                                 "--rootfs", "build/guest/rootfs.tar.gz")
            self.assertEqual(result.returncode, 0, result.stderr)
            with zipfile.ZipFile(apk) as archive:
                self.assertEqual(archive.read("lib/arm64-v8a/libloopy_wayland.so"), arm64_elf(b"jni-fixture"))
                self.assertEqual(archive.read("lib/arm64-v8a/libloopy_runtime.so"),
                                 (ROOT / SUPERVISOR_ARTIFACT).read_bytes())
                self.assertEqual(archive.read("assets/rootfs.tar.gz"), b"guest-rootfs-fixture")
                self.assertEqual(archive.read("assets/terminal.lock.json"), b'{"terminal":"fixture"}\n')
            test_apk = project / "build/loopy-desktop-test.apk"
            with zipfile.ZipFile(test_apk) as archive:
                self.assertIn("classes.dex", archive.namelist())
            receipt = json.loads((project / "build/build-receipt.json").read_text())
            self.assertEqual(receipt["apks"]["app"]["sha256"], hashlib.sha256(apk.read_bytes()).hexdigest())
            self.assertEqual(receipt["apks"]["test"]["sha256"], hashlib.sha256(test_apk.read_bytes()).hexdigest())
            self.assertEqual(receipt["inputs"]["build/native/arm64-v8a/libloopy_wayland.so"],
                             hashlib.sha256(arm64_elf(b"jni-fixture")).hexdigest())
            self.assertEqual(receipt["inputs"][SUPERVISOR_ARTIFACT],
                             hashlib.sha256((ROOT / SUPERVISOR_ARTIFACT).read_bytes()).hexdigest())
            self.assertNotIn("build/native/arm64-v8a/libloopy_runtime.so", receipt["inputs"])
            self.assertEqual(receipt["inputs"]["build/guest/rootfs.tar.gz"],
                             hashlib.sha256(b"guest-rootfs-fixture").hexdigest())
            self.assertEqual(receipt["inputs"]["third_party/terminal.lock.json"],
                             hashlib.sha256(b'{"terminal":"fixture"}\n').hexdigest())
            self.assertNotIn("build/runtime/rootfs.tar.gz", receipt["inputs"])
            self.assertEqual(receipt["rootfs"], "build/guest/rootfs.tar.gz")
            self.assertEqual(receipt["min_sdk"], 28)
            self.assertEqual(receipt["target_sdk"], 36)
            self.assertIn("javac", receipt["tools"])
            self.assertIn("apksigner", receipt["tools"])
            self.assertTrue((project / "build/debug.keystore").is_file())

    def make_project(self, project):
        from tools.android_hidden_stubs import RELATIVE
        lock = json.loads((ROOT / "third_party/shizuku.lock.json").read_text())
        shizuku = [row["path"] for row in lock["artifacts"]]
        shizuku.extend((lock["license"]["path"], lock["annotation_license"]["path"]))
        for relative in (*RELATIVE, "tools/android_hidden_stubs.py", "tools/shizuku_inputs.py",
                         "third_party/shizuku.lock.json", *shizuku, *SUPERVISOR_SOURCES,
                         SUPERVISOR_ARTIFACT, SUPERVISOR_RECEIPT):
            path = project / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((ROOT / relative).read_bytes())
        files = {
            "android/AndroidManifest.xml": '''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
                package="dev.loopy.fixture"><application android:extractNativeLibs="true"
                android:label="Fixture"><activity android:name=".MainActivity" android:exported="true"/>
                </application></manifest>''',
            "android/src/dev/loopy/fixture/MainActivity.java": '''package dev.loopy.fixture;
                public class MainActivity extends android.app.Activity {}''',
            "third_party/NOTICE.md": "fixture license\n",
        }
        for relative, content in files.items():
            path = project / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
        for relative, content in {
            "build/desktop/rootfs.tar.gz": b"rootfs-fixture",
            "build/runtime/rootfs.tar.gz": b"rootfs-fixture",
            "build/runtime/arm64-v8a/libproot.so": arm64_elf(b"proot-fixture"),
            "build/runtime/arm64-v8a/libproot_loader.so": arm64_elf(b"loader-fixture"),
        }.items():
            path = project / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(content)

    def make_instrumentation(self, project):
        manifest = project / "android/TestManifest.xml"
        manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="dev.loopy.fixture.test"><application/>
            <instrumentation android:name=".FixtureTests" android:targetPackage="dev.loopy.fixture"/>
            </manifest>''')
        source = project / "android/test/dev/loopy/fixture/test/FixtureTests.java"
        source.parent.mkdir(parents=True)
        source.write_text('''package dev.loopy.fixture.test;
            public class FixtureTests extends android.app.Instrumentation {
                public String probe() { return new dev.loopy.fixture.MainActivity().getClass().getName(); }
            }''')


if __name__ == "__main__":
    unittest.main()
