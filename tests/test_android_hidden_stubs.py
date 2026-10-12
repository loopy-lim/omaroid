"""Compile-only source boundary tests; no SDK, JVM, D8 or subprocess execution."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("hidden_stubs", ROOT / "tools/android_hidden_stubs.py")
STUBS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(STUBS)


class CompileOnlyBoundaryTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name).resolve()
        for name in (*STUBS.RELATIVE, "tools/android_hidden_stubs.py"):
            target = self.root / name
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes((ROOT / name).read_bytes())

    def test_exact_closure_and_separate_classpath_only_output(self):
        calls = []
        config = {"tools": {"javac": "not-executed-javac"}, "jar": "sdk-jar", "env": {}}
        output = STUBS.compile_stubs(self.root, config, self.root / "workspace",
                                    lambda argv, env: calls.append((argv, env)))
        self.assertEqual(output, self.root / "workspace/hidden-classes")
        self.assertEqual(calls[0][0][-2:], [self.root / name for name in STUBS.RELATIVE])
        self.assertEqual(calls[0][0][-4:-2], ["-d", output])
        self.assertEqual(len(STUBS.checked_inputs(self.root)), 3)
        self.assertNotIn(self.root / "android/src", calls[0][0])

    def test_unexpected_source_is_not_compiled(self):
        (self.root / "android/compile-only/Unexpected.java").write_text("class Unexpected {}")
        with self.assertRaises(ValueError):
            STUBS.checked_inputs(self.root)

    def test_same_bytes_stub_symlink_is_not_accepted(self):
        source = self.root / STUBS.RELATIVE[0]
        replacement = self.root / "copy.java"
        replacement.write_bytes(source.read_bytes())
        source.unlink()
        source.symlink_to(replacement)
        with self.assertRaises(ValueError):
            STUBS.checked_inputs(self.root)

    def test_helper_symlink_is_not_accepted(self):
        helper = self.root / "tools/android_hidden_stubs.py"
        replacement = self.root / "helper.py"
        replacement.write_bytes(helper.read_bytes())
        helper.unlink()
        helper.symlink_to(replacement)
        with self.assertRaises(ValueError):
            STUBS.checked_inputs(self.root)

    def test_compile_only_android_classes_never_enter_dex_inputs(self):
        classes = self.root / "app-classes"
        classes.mkdir()
        STUBS.reject_packaged_stubs(classes)
        (classes / "android/window").mkdir(parents=True)
        (classes / "android/window/WindowInfosListener.class").write_bytes(b"compile-only")
        with self.assertRaises(ValueError):
            STUBS.reject_packaged_stubs(classes)

    def test_separate_output_refuses_reuse(self):
        config = {"tools": {"javac": "not-executed"}, "jar": "sdk-jar", "env": {}}
        STUBS.compile_stubs(self.root, config, self.root / "workspace", lambda argv, env: None)
        with self.assertRaises(FileExistsError):
            STUBS.compile_stubs(self.root, config, self.root / "workspace", lambda argv, env: None)


if __name__ == "__main__":
    unittest.main()
