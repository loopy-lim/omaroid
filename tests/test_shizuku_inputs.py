"""Dependency admission and DEX boundary checks; no SDK/JVM/network/device use."""
import hashlib
import inspect
import io
import json
import os
from pathlib import Path
import shutil
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
import build_android as BUILDER
import shizuku_inputs as SHIZUKU

MIT_URL = ("https://raw.githubusercontent.com/RikkaApps/Shizuku-API/"
           "fc653fa67b73388be5643763d30a5b11fec2c7cb/LICENSE")
APACHE_URL = "https://www.apache.org/licenses/LICENSE-2.0.txt"


def jar_bytes(name, framework=False):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        info = zipfile.ZipInfo("android/Framework.class" if framework else f"fixture/{name}.class")
        archive.writestr(info, b"inert fixture class")
    return buffer.getvalue()


class ShizukuInputTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve() / "project"
        self.root.mkdir()
        self.lock_path = self.root / "third_party/shizuku.lock.json"
        self.lock_path.parent.mkdir()
        self.artifacts = self.root / "third_party/shizuku"
        self.artifacts.mkdir()
        self.rows = []
        for name in ("api", "provider", "aidl", "shared", "annotation"):
            version, extension = ("1.3.0", "jar") if name == "annotation" else ("13.1.5", "aar")
            content = jar_bytes(name)
            if extension == "aar":
                buffer = io.BytesIO()
                with zipfile.ZipFile(buffer, "w") as archive:
                    archive.writestr(zipfile.ZipInfo("classes.jar"), content)
                content = buffer.getvalue()
            path = self.artifacts / f"{name}-{version}.{extension}"
            path.write_bytes(content)
            base = ("https://dl.google.com/dl/android/maven2/androidx/annotation/annotation"
                    if name == "annotation" else f"https://repo.maven.apache.org/maven2/dev/rikka/shizuku/{name}")
            self.rows.append({"name": name, "version": version, "format": extension,
                              "path": path.relative_to(self.root).as_posix(),
                              "url": f"{base}/{version}/{path.name}", "bytes": len(content),
                              "sha256": hashlib.sha256(content).hexdigest(),
                              "license": "Apache-2.0" if name == "annotation" else "MIT"})
        license_file = self.artifacts / "SHIZUKU-MIT-LICENSE.txt"
        license_file.write_bytes(b"MIT fixture")
        self.lock = {"schema": 1, "api_version": "13.1.5", "artifacts": self.rows,
                     "license": {"path": license_file.relative_to(self.root).as_posix(),
                                 "url": MIT_URL, "bytes": 11,
                                 "sha256": hashlib.sha256(b"MIT fixture").hexdigest()}}
        apache_file = self.artifacts / "ANNOTATION-APACHE-LICENSE.txt"
        apache_file.write_bytes(b"Apache fixture\n")
        self.lock["annotation_license"] = {"path": apache_file.relative_to(self.root).as_posix(),
                                            "url": APACHE_URL, "bytes": 15,
                                            "sha256": hashlib.sha256(b"Apache fixture\n").hexdigest()}
        self.write_lock()
        helper = self.root / "tools/shizuku_inputs.py"
        helper.parent.mkdir()
        helper.write_bytes((ROOT / "tools/shizuku_inputs.py").read_bytes())
        source = self.root / "android/src/dev/loopy/desktop/App.java"
        source.parent.mkdir(parents=True)
        source.write_text("package dev.loopy.desktop; class App {}\n")
        self.sources = [source]
        (self.root / "android/AndroidManifest.xml").write_text("<manifest package='fixture'/>\n")

    def write_lock(self):
        self.lock_path.write_text(json.dumps(self.lock, sort_keys=True, indent=2) + "\n")

    def test_all_transitives_license_helper_and_lock_are_receipt_inputs(self):
        result = SHIZUKU.checked_inputs(self.root)
        expected = {self.root / row["path"] for row in self.rows}
        expected.update((self.lock_path, self.root / self.lock["license"]["path"],
                         self.root / self.lock["annotation_license"]["path"],
                         self.root / "tools/shizuku_inputs.py"))
        self.assertEqual(set(result), expected)

    def test_corrupt_artifact_is_rejected_before_zip_or_compiler_use(self):
        (self.root / self.rows[0]["path"]).write_bytes(b"changed payload")
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_wrong_sha_with_matching_size_is_rejected(self):
        self.rows[0]["sha256"] = "0" * 64
        self.write_lock()
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_wrong_size_with_matching_sha_is_rejected(self):
        self.rows[0]["bytes"] += 1
        self.write_lock()
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_license_mutation_is_rejected(self):
        (self.root / self.lock["license"]["path"]).write_bytes(b"MIT changed")
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_annotation_full_license_mutation_is_rejected(self):
        (self.root / self.lock["annotation_license"]["path"]).write_bytes(b"Apache changed\n")
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_installed_apk_license_assets_include_both_full_texts_and_attribution(self):
        assets = self.root / "assets"
        assets.mkdir()
        SHIZUKU.stage_license_assets(self.root, assets)
        self.assertEqual((assets / "SHIZUKU-MIT-LICENSE.txt").read_bytes(), b"MIT fixture")
        self.assertEqual((assets / "ANNOTATION-APACHE-LICENSE.txt").read_bytes(), b"Apache fixture\n")
        notice = (assets / "SHIZUKU-NOTICE.txt").read_text()
        self.assertIn("AndroidX annotation 1.3.0", notice)
        self.assertIn("RikkaW", notice)
        self.assertIn("MIT", notice)
        self.assertIn("Apache-2.0", notice)

    def test_nonregular_input_is_rejected_without_opening_fifo(self):
        path = self.root / self.rows[0]["path"]
        path.unlink()
        os.mkfifo(path)
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_same_bytes_symlink_and_parent_symlink_are_rejected(self):
        path = self.root / self.rows[0]["path"]
        copy = self.root / "same-bytes.aar"
        shutil.copyfile(path, copy)
        path.unlink()
        path.symlink_to(copy)
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)
        path.unlink()
        shutil.copyfile(copy, path)
        relocated = self.root / "relocated"
        self.artifacts.rename(relocated)
        self.artifacts.symlink_to(relocated, target_is_directory=True)
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_helper_or_lock_symlink_is_rejected(self):
        for path in (self.root / "tools/shizuku_inputs.py", self.lock_path):
            with self.subTest(path=path.name):
                content = path.read_bytes()
                replacement = self.root / "replacement"
                replacement.write_bytes(content)
                path.unlink()
                path.symlink_to(replacement)
                with self.assertRaises(ValueError):
                    SHIZUKU.checked_inputs(self.root)
                path.unlink()
                path.write_bytes(content)

    def test_lock_cannot_escape_or_substitute_pinned_artifact_coordinates(self):
        for key, replacement in (("path", "../outside.aar"), ("version", "13.1.6"),
                                 ("url", "https://example.invalid/api.aar"), ("format", "jar")):
            with self.subTest(key=key):
                original = self.rows[0][key]
                self.rows[0][key] = replacement
                self.write_lock()
                with self.assertRaises(ValueError):
                    SHIZUKU.checked_inputs(self.root)
                self.rows[0][key] = original
        self.write_lock()

    def test_missing_duplicate_or_unknown_transitive_is_rejected(self):
        for rows in (self.rows[:-1], self.rows + [self.rows[0]],
                     self.rows[:-1] + [{**self.rows[-1], "name": "unknown"}]):
            with self.subTest(names=[row["name"] for row in rows]):
                self.lock["artifacts"] = rows
                self.write_lock()
                with self.assertRaises(ValueError):
                    SHIZUKU.checked_inputs(self.root)

    def test_bounded_regular_input_does_not_accept_oversized_lock(self):
        self.lock_path.write_bytes(b" " * (65536 + 1))
        with self.assertRaises(ValueError):
            SHIZUKU.checked_inputs(self.root)

    def test_four_aar_classes_and_annotation_are_extracted_once_inside_workspace(self):
        workspace = self.root / "workspace"
        workspace.mkdir()
        jars = SHIZUKU.extract_jars(self.root, workspace)
        self.assertEqual(len(jars), 5)
        self.assertEqual(len(set(jars)), 5)
        for path in jars:
            self.assertTrue(path.is_relative_to(workspace))
            with zipfile.ZipFile(path) as archive:
                self.assertEqual(len(archive.namelist()), 1)
                self.assertTrue(archive.namelist()[0].startswith("fixture/"))
        with self.assertRaises((ValueError, FileExistsError)):
            SHIZUKU.extract_jars(self.root, workspace)

    def test_compile_only_android_classes_are_not_accepted_from_dependency_jars(self):
        row = self.rows[-1]
        content = jar_bytes("injected", framework=True)
        (self.root / row["path"]).write_bytes(content)
        row.update(bytes=len(content), sha256=hashlib.sha256(content).hexdigest())
        self.write_lock()
        workspace = self.root / "workspace"
        workspace.mkdir()
        with self.assertRaises(ValueError):
            SHIZUKU.extract_jars(self.root, workspace)

    def test_build_id_is_canonical_ordered_and_changes_with_each_content_input(self):
        second = self.sources[0].with_name("Other.java")
        second.write_text("package dev.loopy.desktop; class Other {}\n")
        first_id, version = SHIZUKU.build_identity(self.root, [*self.sources, second])
        self.assertRegex(first_id, r"^[0-9a-f]{64}$")
        self.assertGreaterEqual(version, 1)
        self.assertLessEqual(version, 0xfffffff)
        self.assertEqual(SHIZUKU.build_identity(self.root, [second, *self.sources]), (first_id, version))
        relocated = self.root.parent / "same-project-new-path"
        shutil.copytree(self.root, relocated)
        self.assertEqual(SHIZUKU.build_identity(relocated, [relocated / source.relative_to(self.root)
                                                          for source in [*self.sources, second]]),
                         (first_id, version))
        for path in (self.sources[0], self.root / "android/AndroidManifest.xml", self.lock_path):
            with self.subTest(input=path.name):
                original = path.read_bytes()
                path.write_bytes(original + b"\n")
                self.assertNotEqual(SHIZUKU.build_identity(self.root, [*self.sources, second])[0], first_id)
                path.write_bytes(original)
        row = self.rows[-1]
        changed = jar_bytes("annotation_changed")
        (self.root / row["path"]).write_bytes(changed)
        row.update(bytes=len(changed), sha256=hashlib.sha256(changed).hexdigest())
        self.write_lock()
        self.assertNotEqual(SHIZUKU.build_identity(self.root, [*self.sources, second])[0], first_id)

    def test_build_id_rejects_sources_outside_root_or_via_symlink(self):
        outside = self.root.parent / "Outside.java"
        outside.write_text("class Outside {}")
        with self.assertRaises(ValueError):
            SHIZUKU.build_identity(self.root, [outside])
        source = self.sources[0]
        source.unlink()
        source.symlink_to(outside)
        with self.assertRaises(ValueError):
            SHIZUKU.build_identity(self.root, [source])

    def test_service_version_uses_first_seven_hex_digits_with_nonzero_floor(self):
        self.assertEqual(SHIZUKU.version_for_id("1234567" + "f" * 57), 0x1234567)
        self.assertEqual(SHIZUKU.version_for_id("0" * 64), 1)
        self.assertEqual(SHIZUKU.version_for_id("f" * 64), 0xfffffff)
        with self.assertRaises(ValueError):
            SHIZUKU.version_for_id("not-a-sha256")


class DependencyDexBoundaryTests(unittest.TestCase):
    def test_app_has_program_dependencies_but_test_apk_has_classpath_only_dependencies(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            calls = []
            tool_dir = root / "fake-tools"
            tool_dir.mkdir()
            (tool_dir / "core-lambda-stubs.jar").write_bytes(b"inert")
            config = {"tools": {name: tool_dir / name for name in
                                ("javac", "aapt2", "d8", "zipalign", "apksigner")},
                      "jar": root / "android.jar", "env": {}}
            jars = [root / f"{name}.jar" for name in ("api", "provider", "aidl", "shared", "annotation")]
            def fake_run(command, env):
                calls.append(command)
                tool = Path(command[0]).name
                if tool == "aapt2":
                    with zipfile.ZipFile(command[command.index("-o") + 1], "w") as archive:
                        archive.writestr("AndroidManifest.xml", b"fixture")
                elif tool == "d8":
                    (Path(command[command.index("--output") + 1]) / "classes.dex").write_bytes(b"fixture")
                elif tool == "zipalign" and "-f" in command:
                    shutil.copyfile(command[-2], command[-1])
                elif tool == "apksigner" and "sign" in command:
                    shutil.copyfile(command[-1], command[command.index("--out") + 1])
                return ""
            kwargs = {"dependency_jars": jars} if "dependency_jars" in inspect.signature(BUILDER.compile_apk).parameters else {}
            with patch.object(BUILDER, "run", fake_run):
                app_classes = BUILDER.compile_apk(config, root / "manifest.xml", [], root / "app",
                                                  root / "app.apk", root / "keys", hidden_classes=root / "hidden", **kwargs)
                BUILDER.compile_apk(config, root / "test-manifest.xml", [], root / "test",
                                    root / "test.apk", root / "keys", app_classes=app_classes,
                                    hidden_classes=root / "hidden", **kwargs)
            javac = [call for call in calls if Path(call[0]).name == "javac"]
            dex = [call for call in calls if Path(call[0]).name == "d8"]
            for jar in jars:
                for call in javac:
                    self.assertIn(str(jar), call[call.index("-classpath") + 1].split(os.pathsep))
                self.assertIn(jar, dex[0])
                test_classpath = [dex[1][index + 1] for index, value in enumerate(dex[1])
                                  if value == "--classpath"]
                self.assertIn(jar, test_classpath)
                test_program = [value for index, value in enumerate(dex[1])
                                if index > 0 and str(value).endswith((".jar", ".class"))
                                and dex[1][index - 1] not in ("--classpath", "--lib")]
                self.assertNotIn(jar, test_program)
            self.assertEqual(dex[0][dex[0].index("--classpath") + 1], root / "hidden")
            self.assertEqual(dex[1][dex[1].index("--classpath") + 1], root / "hidden")
            self.assertNotIn(root / "hidden", [value for value in dex[0] if value in jars])


if __name__ == "__main__":
    unittest.main()
