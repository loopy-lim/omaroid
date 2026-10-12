#!/usr/bin/env python3
"""Build a source-pinned Android API 28 VirGL GLES vtest server; no APK integration."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import urllib.request
try:
    from tools import virgl_egl_overlay, virgl_shader_overlay, virgl_context_overlay
except ModuleNotFoundError:
    import virgl_egl_overlay, virgl_shader_overlay, virgl_context_overlay

ROOT = Path(__file__).resolve().parents[1]
LOCK = ROOT / "third_party/virgl.lock.json"
BUILD = ROOT / "build/virgl"
PROOF = ROOT / "build/virgl-context-regression-20261008-02/regression.json"
CACHE = ROOT / "build/third-party/virgl"
SYSTEM_LIBS = {"libc.so", "libdl.so", "libm.so", "libEGL.so", "libGLESv2.so", "liblog.so"}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def verified_download(url, expected, output):
    """Never use or publish bytes that do not match the pinned source digest."""
    if output.exists():
        if digest(output) != expected:
            raise RuntimeError(f"SHA-256 mismatch for cached source: {output}")
        return output
    output.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(url, timeout=45) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != expected:
        raise RuntimeError(f"SHA-256 mismatch for downloaded source: {url}")
    temporary = output.with_suffix(output.suffix + ".tmp")
    temporary.write_bytes(data)
    os.replace(temporary, output)
    return output


def extract_source(archive, destination):
    """Validate every entry before writing; preserve safe links, reject path escapes."""
    with tarfile.open(archive) as source:
        members = source.getmembers()
        for member in members:
            if not (member.isfile() or member.isdir() or member.issym() or member.islnk()):
                raise RuntimeError(f"Unexpected source archive entry: {member.name}")
            tarfile.data_filter(member, str(destination))
        destination.mkdir(parents=True, exist_ok=True)
        source.extractall(destination, members=members, filter="data")
    projects = list(destination.iterdir())
    if len(projects) != 1 or not projects[0].is_dir():
        raise RuntimeError(f"Source archive must contain one project directory: {archive}")
    return projects[0]


def check_elf_header(path):
    header = path.read_bytes()[:20]
    if (len(header) < 20 or header[:6] != b"\x7fELF\x02\x01"
            or int.from_bytes(header[16:18], "little") != 3
            or int.from_bytes(header[18:20], "little") != 183):
        raise RuntimeError(f"Expected AArch64 ELF64 little-endian PIE: {path}")


def check_android_binary(path):
    try:
        from tools.android_elf import verify_android_elf
    except ModuleNotFoundError:
        from android_elf import verify_android_elf
    check_elf_header(path)
    return verify_android_elf(path.read_bytes())


def check_dependencies(dynamic, allowed):
    needed = re.findall(r"\(NEEDED\).*\[([^\]]+)\]", dynamic)
    unsupported = set(needed) - allowed
    if unsupported:
        raise RuntimeError(f"Unexpected ELF dependencies: {sorted(unsupported)}")
    return needed


def run(command, *, env=None, cwd=None, log=None):
    result = subprocess.run(list(map(str, command)), env=env, cwd=cwd,
                            text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if log:
        with log.open("a") as stream:
            stream.write("$ " + " ".join(map(str, command)) + "\n" + result.stdout)
    if result.returncode:
        raise RuntimeError(f"Command failed ({result.returncode}): {command[0]}\n"
                           f"{result.stdout[-3500:]}\nLog: {log}")
    return result.stdout.strip()


def replace_once(path, before, after):
    text = path.read_text()
    if text.count(before) != 1:
        raise RuntimeError(f"Pinned source overlay does not match: {path}, {before[:60]}")
    path.write_text(text.replace(before, after))


def native_crash_reporting(path):
    # The upstream printf/exit SIGSEGV handler hides Android tombstones and is
    # not async-signal-safe. Preserve the platform reporter in the owned child.
    text = path.read_text()
    call = '      vtest_server_set_signal_segv();'
    if text.count(call) != 2:
        raise RuntimeError('Pinned vtest SIGSEGV registration sites changed')
    path.write_text(text.replace(call, '#ifndef __ANDROID__\n' + call + '\n#endif'))


def toolchain(ndk, lock):
    properties = ndk / "source.properties"
    if not properties.is_file() or f"Pkg.Revision = {lock['ndk']}" not in properties.read_text():
        raise RuntimeError(f"Expected Android NDK {lock['ndk']}: {ndk}")
    host = "darwin-x86_64" if sys.platform == "darwin" else "linux-x86_64"
    base = ndk / "toolchains/llvm/prebuilt" / host / "bin"
    tools = {name: base / name for name in
             (f"aarch64-linux-android{lock['min_sdk']}-clang", "llvm-ar", "llvm-strip", "llvm-readelf")}
    missing = [str(path) for path in tools.values() if not path.is_file()]
    if missing:
        raise RuntimeError(f"Missing pinned NDK tools: {missing}")
    return tools


def build_directory(output_dir):
    """Explicit candidate builds cannot replace existing work or frozen evidence."""
    if output_dir is None:
        raise RuntimeError("Isolated context candidate output is required")
    output = Path(output_dir).resolve()
    base = (ROOT / 'build').resolve()
    if output == base or not output.is_relative_to(base):
        raise RuntimeError('Candidate output must be inside the workspace build directory')
    if output.exists():
        raise RuntimeError(f'Candidate output already exists; choose a fresh directory: {output}')
    return output


def build(args):
    build_dir = build_directory(args.output_dir)
    lock = json.loads(LOCK.read_text())
    proof = json.loads(PROOF.read_text())
    if proof.get("status") != "passed" or len(proof.get("cases", [])) != 6:
        raise RuntimeError("Real GLES baseline/fixed context proof is required")
    protected = {str(p.relative_to(ROOT)): digest(p) for p in
                 (BUILD / "arm64-v8a/libvirgl_server.so", BUILD / "arm64-v8a/libvirgl_server.receipt.json")}
    inputs = {str(path.relative_to(ROOT)): digest(path)
              for path in (LOCK, Path(__file__), Path(virgl_egl_overlay.__file__),
                           Path(virgl_shader_overlay.__file__), Path(virgl_context_overlay.__file__),
                           ROOT / 'tools/android_elf.py', PROOF, ROOT / 'tools/probe_virgl_context_isolation.py',
                           ROOT / 'tests/native/virgl_context_isolation.c')}
    tools = toolchain(args.ndk, lock)
    meson = args.meson.resolve()
    ninja = args.ninja.resolve()
    for tool in (meson, ninja):
        if not tool.is_file():
            raise RuntimeError(f"Missing build tool: {tool}. See guest-gpu-alternatives.md setup.")
    tool_inputs = {str(path): digest(path) for path in
                   (*tools.values(), meson, ninja, args.ndk / 'source.properties')}
    if run([meson, "--version"]) != lock["meson"]:
        raise RuntimeError(f"Expected Meson {lock['meson']}")
    yaml_version = run([meson.parent / "python3", "-c", "import yaml; print(yaml.__version__)"])
    if yaml_version != lock["host_python_yaml"]:
        raise RuntimeError(f"Expected host PyYAML {lock['host_python_yaml']}")
    build_dir.mkdir(parents=True, exist_ok=True)
    log = build_dir / "build.log"
    log.write_text("")
    archives = {name: verified_download(spec["url"], spec["sha256"], CACHE / spec["filename"])
                for name, spec in lock["sources"].items()}
    patch_url = ("https://raw.githubusercontent.com/termux/termux-packages/"
                 f"{lock['termux_commit']}/packages/virglrenderer-android/")
    patches = [verified_download(patch_url + spec["filename"], spec["sha256"],
                                CACHE / spec["filename"]) for spec in lock["patches"]]
    license_spec = lock["termux_license"]
    license_path = verified_download(license_spec["url"], license_spec["sha256"], CACHE / "Termux-LICENSE.md")
    work = build_dir / "work"
    if work.exists():
        shutil.rmtree(work)
    work.mkdir()
    source = extract_source(archives["virglrenderer"], work / "virgl-source")
    epoxy = extract_source(archives["libepoxy"], work / "epoxy-source")
    for patch in patches:
        if patch.name.startswith("0001-"):
            # Upstream 1.3.0 moved the host declarations; retain Termux's exact
            # Android semantics with guarded replacements rather than patch fuzz.
            meson_file = source / "meson.build"
            replace_once(meson_file, "with_host_darwin = host_machine.system() == 'darwin'",
                         "with_host_darwin = host_machine.system() == 'darwin'\n"
                         "with_host_android = host_machine.system() == 'android'")
            replace_once(meson_file, "if with_host_windows or with_host_darwin\n",
                         "if with_host_windows or with_host_darwin or with_host_android\n")
            adapted = work / "0001-android-winsys.patch"
            marker = "diff -ur orig/src/vrend/vrend_winsys.c"
            text = patch.read_text()
            if text.count(marker) != 1:
                raise RuntimeError("Pinned Android winsys patch changed")
            adapted.write_text(marker + text.split(marker, 1)[1])
            run(["patch", "-p1", "-F", "0", "-i", adapted], cwd=source, log=log)
        else:
            run(["patch", "-p1", "-F", "0", "-i", patch], cwd=source, log=log)
    egl_overlay = virgl_egl_overlay.apply(source)
    shader_overlay = virgl_shader_overlay.apply(source)
    context_overlay = virgl_context_overlay.apply(source)
    if digest(context_overlay[0]) != proof["api_fixed_sha256"]:
        raise RuntimeError("Android context API differs from actual GLES regression source")
    server_source = source / 'vtest/vtest_server.c'
    native_crash_reporting(server_source)
    prefix = work / "prefix"
    cross = work / "android.cross"
    compiler = tools[f"aarch64-linux-android{lock['min_sdk']}-clang"]
    cross.write_text(f"""[binaries]
c = {str(compiler)!r}
ar = {str(tools['llvm-ar'])!r}
strip = {str(tools['llvm-strip'])!r}
pkg-config = '/usr/bin/false'
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
[properties]
needs_exe_wrapper = true
[built-in options]
c_args = ['-ffile-prefix-map={ROOT}=.', '-fPIC']
c_link_args = ['-Wl,-z,max-page-size=16384', '-Wl,-z,common-page-size=16384']
""")
    env = dict(os.environ)
    env["PATH"] = str(meson.parent) + os.pathsep + str(ninja.parent) + os.pathsep + env.get("PATH", "")
    env["PYTHONNOUSERSITE"] = "1"
    env["PKG_CONFIG_LIBDIR"] = str(prefix / "lib/pkgconfig")
    env.pop("PKG_CONFIG_PATH", None)
    common = ["--cross-file", cross, "--prefix", prefix, "--libdir", "lib",
              "--buildtype=release", "-Ddefault_library=static"]
    epoxy_build = work / "epoxy-build"
    run([meson, "setup", epoxy_build, epoxy, *common, "-Degl=yes", "-Dglx=no", "-Dx11=false",
         "-Dtests=false", "-Ddocs=false"], env=env, log=log)
    run([ninja, "-C", epoxy_build, "install"], env=env, log=log)
    # An explicit static dependency avoids accidentally finding macOS host .pc libraries.
    meson_file = source / "meson.build"
    replace_once(meson_file, "epoxy_dep = dependency('epoxy', version: '>= 1.5.4')",
                 "epoxy_dep = declare_dependency(\n"
                 f"  include_directories: include_directories({str(prefix / 'include')!r}),\n"
                 f"  link_args: [{str(prefix / 'lib/libepoxy.a')!r}, '-ldl'],\n"
                 "  variables: {'epoxy_has_egl': '1', 'epoxy_has_glx': '0'})")
    for name in ("egl", "glx"):
        replace_once(meson_file, f"get_variable(pkgconfig: 'epoxy_has_{name}')",
                     f"get_variable(internal: 'epoxy_has_{name}')")
    virgl_build = work / "virgl-build"
    run([meson, "setup", virgl_build, source, *common, "-Dplatforms=egl", "-Dvenus=false",
         "-Ddrm-renderers=[]", "-Dvideo=false", "-Dtests=false", "-Dfuzzer=false",
         "-Dtracing=none"], env=env, log=log)
    run([ninja, "-C", virgl_build, "vtest/virgl_test_server"], env=env, log=log)
    candidate = virgl_build / "vtest/virgl_test_server"
    alignment = check_android_binary(candidate)
    dynamic = run([tools["llvm-readelf"], "-d", candidate])
    needed = check_dependencies(dynamic, SYSTEM_LIBS)
    program = run([tools["llvm-readelf"], "-l", candidate])
    if "Requesting program interpreter: /system/bin/linker64" not in program:
        raise RuntimeError("Android ELF interpreter is not /system/bin/linker64")
    if "PIE" not in dynamic:
        raise RuntimeError("Android server is not a PIE executable")
    metadata = build_dir / "notices"
    metadata.mkdir(exist_ok=True)
    for label, project in (("virglrenderer", source), ("libepoxy", epoxy)):
        shutil.copyfile(project / "COPYING", metadata / f"COPYING-{label}")
    shutil.copyfile(license_path, metadata / "Termux-LICENSE.md")
    (metadata / "NOTICE.md").write_text(
        "# Android VirGL server source notices\n\n"
        "virglrenderer 1.3.0 and libepoxy 1.5.10: MIT; full notices in COPYING-* files.\n"
        f"Termux Android package patches: commit {lock['termux_commit']}; package license applies.\n"
        "Loopy build overlay: static libepoxy, guarded EGL core/KHR checks, actual binding and cleanup.\n"
        "Context-owned 1x1 pbuffer fallback; no ANGLE/Venus/GBM/GLX/X11/video.\n"
        "Public caps probes and new client initialization return through tracked HOST context.\n"
        "GLES broadcast color outputs omit EXT_blend_func_extended; ordinary fragment shaders retain it.\n"
        "vtest uses its upstream kernel memfd syscall and actual shared-memory check; no ashmem bypass.\n"
        "The source archive/patch digests are recorded in third_party/virgl.lock.json.\n"
        f"Generated patched source is under {work.relative_to(ROOT)}; no APK/device rendering acceptance.\n")
    if any(digest(ROOT / path) != sha for path, sha in inputs.items()):
        raise RuntimeError("Build inputs changed during compilation")
    if any(digest(ROOT / path) != sha for path, sha in protected.items()):
        raise RuntimeError("Protected canonical server changed during candidate compilation")
    if any(digest(Path(path)) != sha for path, sha in tool_inputs.items()):
        raise RuntimeError("Pinned compiler/build tool changed during candidate compilation")
    output = build_dir / "arm64-v8a/libvirgl_server.so"
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(".so.tmp")
    shutil.copyfile(candidate, temporary)
    run([tools["llvm-strip"], temporary], log=log)
    os.replace(temporary, output)
    receipt = {"schema_version": 1, "inputs": inputs, "lock": lock,
               "android_elf": alignment,
               "artifact": {"path": str(output.relative_to(ROOT)), "sha256": digest(output),
                            "bytes": output.stat().st_size, "needed": needed},
               "tools": {"meson": lock["meson"], "host_python_yaml": yaml_version,
                         "ninja": run([ninja, "--version"]),
                         "compiler": run([compiler, "--version"]).splitlines()[0]},
               "source_overlay_sha256": {str(path.relative_to(ROOT)): digest(path)
                                         for path in (meson_file, source / "src/vrend/vrend_winsys.c",
                                                      server_source, *egl_overlay, *shader_overlay, *context_overlay)},
               "prepared_source_sha256": {str(path.relative_to(ROOT)): digest(path)
                                            for project in (source, epoxy) for path in sorted(project.rglob('*'))
                                            if path.is_file()},
               "compiled_command_inputs": {str(path.relative_to(ROOT)): digest(path) for path in
                                             (cross, epoxy_build / 'compile_commands.json',
                                              virgl_build / 'compile_commands.json', log)},
               "tool_input_sha256": tool_inputs,
               "log": str(log.relative_to(ROOT)), "notices": str(metadata.relative_to(ROOT)),
               "context_isolation_regression": {"path": str(PROOF.relative_to(ROOT)), "sha256": digest(PROOF)},
               "protected_canonical": protected,
               "invocation": ["libvirgl_server.so", "--no-fork", "--multi-clients", "--use-egl-surfaceless", "--use-gles",
                              "--socket-path=<same-app-private-session-path>"],
               "acceptance": "Build only; app UID, shared FD, Mesa pixel probe and display WSI unverified"}
    output.with_suffix(".receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, default=Path.home() / "Library/Android/sdk/ndk/27.1.12297006")
    parser.add_argument("--meson", type=Path, default=BUILD / "venv/bin/meson")
    parser.add_argument("--ninja", type=Path, default=Path.home() / "Library/Android/sdk/cmake/3.22.1/bin/ninja")
    parser.add_argument("--output-dir", type=Path, required=True,
                        help="Fresh directory under workspace build/; preserves the canonical server and work")
    args = parser.parse_args()
    try:
        build(args)
    except (RuntimeError, OSError, tarfile.TarError) as error:
        print(f"VirGL build failed: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
