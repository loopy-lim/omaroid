"""Two Android16 compile-only ABI declarations; never application/D8 source inputs."""
from pathlib import Path
import os
import stat

RELATIVE = (
    "android/compile-only/android/view/InputWindowHandle.java",
    "android/compile-only/android/window/WindowInfosListener.java",
)


def checked_inputs(root):
    root = Path(root).resolve()
    directory = root / "android/compile-only"
    expected = {root / name for name in RELATIVE}
    actual = set()
    for path in directory.rglob("*"):
        info = path.lstat()
        if stat.S_ISLNK(info.st_mode):
            raise ValueError("Compile-only ABI symlink denied")
        if stat.S_ISREG(info.st_mode):
            actual.add(path)
        elif not stat.S_ISDIR(info.st_mode):
            raise ValueError("Compile-only ABI special file denied")
    if actual != expected:
        raise ValueError("Unexpected or missing compile-only ABI source")
    helper = root / "tools/android_hidden_stubs.py"
    for path in expected | {helper}:
        if not stat.S_ISREG(path.lstat().st_mode):
            raise ValueError("Compile-only ABI input must be regular")
        current = path
        while current != root:
            if stat.S_ISLNK(current.lstat().st_mode):
                raise ValueError("Compile-only ABI parent symlink denied")
            current = current.parent
    return [root / name for name in RELATIVE] + [helper]


def compile_stubs(root, config, workspace, run):
    """Return a classpath-only directory. Caller adds all checked inputs to its receipt."""
    inputs = checked_inputs(root)
    output = Path(workspace) / "hidden-classes"
    output.mkdir(parents=True, exist_ok=False)
    run([config["tools"]["javac"], "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-Xlint:-options", "-bootclasspath", config["jar"], "-classpath", config["jar"],
         "-d", output, *inputs[:-1]], config["env"])
    return output


def reject_packaged_stubs(classes):
    """Call before D8: only real app classes may enter the application class directory."""
    classes = Path(classes)
    if (classes / "android").exists():
        raise ValueError("Compile-only Android ABI cannot enter application DEX inputs")


def classpath(jar, hidden_classes, app_classes=None):
    values = [str(jar), str(hidden_classes)]
    if app_classes is not None:
        values.append(str(app_classes))
    return os.pathsep.join(values)
