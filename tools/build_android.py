#!/usr/bin/env python3
"""Build the Java Android app with installed SDK tools, without Gradle."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from proot_inputs import CompatError, select_proot
from virgl_inputs import checked_inputs as virgl_inputs
from virgl_context_inputs import checked_inputs as virgl_context_inputs
from zstd_inputs import checked_inputs as zstd_inputs
from omarchy_catalog import checked_catalog
from arch_profile_inputs import checked_inputs as arch_profile_inputs
from alpine_profile_inputs import checked_inputs as alpine_profile_inputs
from cache_files_inputs import checked_inputs as cache_files_inputs
from omarchy_input_inputs import checked_inputs as omarchy_input_inputs
from omarchy_native_inputs import checked_inputs as omarchy_native_inputs
from omarchy_watchdog_inputs import checked_inputs as omarchy_watchdog_inputs
from omarchy_watchdog_v4_inputs import checked_inputs as omarchy_watchdog_v4_inputs
from wayland_host_inputs import checked_inputs as wayland_host_inputs
from wayland_client_owner_inputs import checked_inputs as wayland_client_owner_inputs
from omarchy_remote_inputs import checked_inputs as omarchy_remote_inputs
from android_elf import verify_android_elf
from runtime_reaping_inputs import checked_inputs as runtime_reaping_inputs, input_name, apk_entry
from runtime_supervisor_inputs import checked_inputs as runtime_supervisor_inputs
import android_hidden_stubs
import shizuku_inputs


API = 36
MIN_API = 28
BUILD_TOOLS = "36.1.0"
ANDROID = "{http://schemas.android.com/apk/res/android}"
JBR = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")
ROOT = Path(__file__).resolve().parents[1]


class BuildError(Exception):
    """An unavailable input/tool or unsuccessful compilation."""


def run(command, env, allowed_codes=(0,)):
    result = subprocess.run(list(map(str, command)), env=env, text=True,
                            capture_output=True)
    output = (result.stdout + result.stderr).strip()
    if result.returncode not in allowed_codes:
        raise BuildError(f"{Path(command[0]).name} failed ({result.returncode}):\n{output}")
    return output


def discover_tools(sdk_arg=None, jdk_arg=None):
    env = dict(os.environ)
    # Explicit configuration is authoritative; an invalid JDK must never vanish.
    configured = jdk_arg or env.get("JAVA_HOME")
    origin = "--jdk" if jdk_arg else "JAVA_HOME"
    candidates = [Path(configured)] if configured else [JBR]
    if not configured:
        system_javac = shutil.which("javac")
        if system_javac:
            candidates.append(Path(system_javac).resolve().parent.parent)
    jdk = None
    for candidate in candidates:
        if all(os.access(candidate / "bin" / tool, os.X_OK)
               for tool in ("java", "javac", "keytool")):
            try:
                run([candidate / "bin/javac", "-version"], env)
                run([candidate / "bin/java", "-version"], env)
                jdk = candidate.resolve()
                break
            except BuildError:
                if configured:
                    raise BuildError(f"Invalid JDK configured by {origin}: {candidate}")
    if jdk is None:
        detail = f" configured by {origin}: {configured}" if configured else ""
        raise BuildError(f"JDK unavailable{detail}; select a JDK with java, javac and keytool")
    sdk = Path(sdk_arg or env.get("ANDROID_SDK_ROOT") or env.get("ANDROID_HOME")
               or Path.home() / "Library/Android/sdk").expanduser().resolve()
    android_jar = sdk / f"platforms/android-{API}/android.jar"
    if not android_jar.is_file():
        raise BuildError(f"SDK platform unavailable: {android_jar}")
    tool_dir = sdk / "build-tools" / BUILD_TOOLS
    tools = {name: tool_dir / name for name in ("aapt2", "d8", "zipalign", "apksigner")}
    tools.update({name: jdk / "bin" / name for name in ("java", "javac", "keytool")})
    for name, path in tools.items():
        if not os.access(path, os.X_OK):
            raise BuildError(f"SDK/JDK tool unavailable: {name}: {path}")
    env["JAVA_HOME"] = str(jdk)
    env["PATH"] = str(jdk / "bin") + os.pathsep + env.get("PATH", "")
    return {"sdk": sdk, "jdk": jdk, "jar": android_jar, "tools": tools, "env": env}


def require_inputs(root, rootfs_arg=None, cache_files_arg=None, virgl_arg=None, wayland_arg=None, runtime_arg=None):
    root = root.resolve()
    manifest = root / "android/AndroidManifest.xml"
    sources = sorted((root / "android/src").rglob("*.java"))
    runtime = root / "build/runtime"
    proot, compat_inputs = select_proot(root, runtime / "arm64-v8a/libproot.so")
    # PRoot embeds an offset into its loader: always package the compiled pair.
    loader = (proot.with_name("libproot_loader.so") if compat_inputs
              else runtime / "arm64-v8a/libproot_loader.so")
    rootfs = Path(rootfs_arg) if rootfs_arg is not None else root / "build/desktop/rootfs.tar.gz"
    rootfs = (rootfs if rootfs.is_absolute() else root / rootfs).resolve()
    if not rootfs.is_relative_to(root):
        raise BuildError("Configured rootfs must stay inside project root")
    required = [manifest, rootfs, root / "third_party/NOTICE.md",
                proot, loader]
    missing = [str(path.relative_to(root)) for path in required if not path.is_file()]
    if not sources:
        missing.append("android/src/**/*.java")
    if missing:
        raise BuildError("Missing build input(s): " + ", ".join(missing))
    try:
        tree = ET.parse(manifest).getroot()
    except ET.ParseError as exc:
        raise BuildError(f"Invalid Android manifest: {exc}") from exc
    application = tree.find("application")
    if application is None or application.get(ANDROID + "extractNativeLibs") != "true":
        raise BuildError("Android manifest must set application android:extractNativeLibs=\"true\" "
                         "so PRoot executables are extracted")
    uses_sdk = tree.find("uses-sdk")
    if uses_sdk is not None:
        for attribute, expected in (("minSdkVersion", MIN_API), ("targetSdkVersion", API)):
            value = uses_sdk.get(ANDROID + attribute)
            if value is not None and value != str(expected):
                raise BuildError(f"Android manifest {attribute} must be {expected}")
    tests = sorted((root / "android/test").rglob("*.java"))
    if tests and not (root / "android/TestManifest.xml").is_file():
        raise BuildError("Missing build input: android/TestManifest.xml (instrumentation sources exist)")
    assets_dir = root / "android/assets"
    if assets_dir.exists() and any(path.is_file() and (path.suffix == ".pyc" or "__pycache__" in path.parts)
                                   for path in assets_dir.rglob("*")):
        raise BuildError("Host Python bytecode cannot be packaged in Android assets")
    for name in ("rootfs.tar.gz", "THIRD_PARTY_NOTICE.md", "terminal.lock.json", "desktop.lock.json", "proot-compat-receipt.json", "ZSTD-LICENSE.txt",
                 "SHIZUKU-MIT-LICENSE.txt", "ANNOTATION-APACHE-LICENSE.txt", "SHIZUKU-NOTICE.txt"):
        if (assets_dir / name).exists():
            raise BuildError(f"Reserved runtime asset name: android/assets/{name}")
    native = [proot, loader]
    for name in ("libloopy_wayland.so",):
        if wayland_arg is not None: continue
        optional_native = root / "build/native/arm64-v8a" / name
        if optional_native.is_file():
            native.append(optional_native)
    try:
        wayland, wayland_sources = (wayland_client_owner_inputs(root, wayland_arg) if wayland_arg is not None
                                    else (None, []))
    except (ValueError, OSError, KeyError) as error:
        raise BuildError(str(error)) from error
    if wayland is not None: native.append(wayland)
    try:
        selected_runtime, runtime_sources = (runtime_reaping_inputs(root, runtime_arg)
            if runtime_arg is not None else runtime_supervisor_inputs(root))
    except (ValueError, OSError, KeyError) as error:
        raise BuildError(str(error)) from error
    runtime_verifier = Path(__file__).with_name("runtime_reaping_inputs.py" if runtime_arg is not None
                                              else "runtime_supervisor_inputs.py")
    if selected_runtime is not None: native.append(selected_runtime)
    try:
        virgl, virgl_sources = (virgl_context_inputs(root, virgl_arg) if virgl_arg is not None
                                else virgl_inputs(root))
    except ValueError as error:
        raise BuildError(str(error)) from error
    if virgl is not None: native.append(virgl)
    try:
        zstd, zstd_sources = zstd_inputs(root)
    except ValueError as error:
        raise BuildError(str(error)) from error
    if zstd is not None: native.append(zstd)
    try:
        cache_files, cache_files_sources = cache_files_inputs(root, cache_files_arg)
    except ValueError as error:
        raise BuildError(str(error)) from error
    if cache_files is not None: native.append(cache_files)
    try:
        catalog_sources = checked_catalog(root, zstd)
    except (ValueError, KeyError) as error:
        raise BuildError(str(error)) from error
    for library in native:
        try:
            verify_android_elf(library.read_bytes())
        except ValueError as error:
            raise BuildError(f"{library.relative_to(root)}: {error}") from error
    inputs = required + sources + tests + compat_inputs + [path for path in native if path not in required]
    inputs.extend(virgl_sources)
    inputs.extend(zstd_sources)
    inputs.extend(cache_files_sources)
    inputs.extend(wayland_sources)
    inputs.extend(runtime_sources)
    inputs.append(Path(__file__).with_name("runtime_reaping_inputs.py"))
    inputs.extend(catalog_sources)
    try:
        inputs.extend(android_hidden_stubs.checked_inputs(root))
        inputs.extend(shizuku_inputs.checked_inputs(root))
        inputs.extend(arch_profile_inputs(root))
        inputs.extend(alpine_profile_inputs(root))
        inputs.extend(omarchy_input_inputs(root))
        inputs.extend(omarchy_native_inputs(root))
        inputs.extend(omarchy_watchdog_inputs(root))
        inputs.extend(omarchy_watchdog_v4_inputs(root))
        if wayland_arg is None: inputs.extend(wayland_host_inputs(root))
        if (root / "android/assets/omarchy-runtime.properties").exists():
            inputs.extend(omarchy_remote_inputs(root))
    except (ValueError, OSError, KeyError) as error:
        raise BuildError(str(error)) from error
    virgl_verifier = "tools/virgl_context_inputs.py" if virgl_arg is not None else "tools/virgl_inputs.py"
    wayland_verifier = "tools/wayland_client_owner_inputs.py" if wayland_arg is not None else "tools/wayland_host_inputs.py"
    if virgl is not None: inputs.append(Path(__file__).with_name(Path(virgl_verifier).name))
    terminal_lock = root / "third_party/terminal.lock.json"
    if terminal_lock.is_file():
        inputs.append(terminal_lock)
    desktop_lock = root / "third_party/desktop.lock.json"
    if desktop_lock.is_file():
        inputs.append(desktop_lock)
    if tests:
        inputs.append(root / "android/TestManifest.xml")
    for directory in (assets_dir, root / "android/res"):
        if directory.exists():
            inputs.extend(sorted(path for path in directory.rglob("*") if path.is_file()))
    return {"manifest": manifest, "sources": sources, "test_sources": tests,
            "native": native, "inputs": sorted(set(inputs)), "rootfs": rootfs,
            "cache_files_candidate": str(cache_files.parent.relative_to(root)) if cache_files_arg is not None else None,
            "virgl_candidate": str(virgl.parent.parent.relative_to(root)) if virgl_arg is not None else None,
            "virgl_input_verifier": virgl_verifier,
            "wayland_host_candidate": str(wayland.parent.parent.relative_to(root)) if wayland_arg is not None else None,
            "wayland_host_input_verifier": wayland_verifier,
            "runtime_candidate": str(selected_runtime.parent.parent.relative_to(root)) if runtime_arg is not None else None,
            "runtime_input_verifier": input_name(root, runtime_verifier) if runtime_verifier is not None else None,
            "selected_runtime": selected_runtime,
            "terminal_lock": terminal_lock if terminal_lock.is_file() else None,
            "zstd_license": zstd.with_name("ZSTD-LICENSE.txt") if zstd is not None else None,
            "desktop_lock": desktop_lock if desktop_lock.is_file() else None}


def tool_versions(config):
    commands = {"java": ["-version"], "javac": ["-version"], "keytool": ["-help"],
                "aapt2": ["version"], "d8": ["--version"], "zipalign": [],
                "apksigner": ["version"]}
    versions = {}
    for name, args in commands.items():
        output = run([config["tools"][name], *args], config["env"],
                     allowed_codes=(0, 2) if name == "zipalign" else (0,))
        first_line = output.splitlines()[0] if output else "unknown"
        versions[name] = {"path": str(config["tools"][name]), "version": first_line,
                          "sha256": sha256(config["tools"][name])}
    return versions


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def assemble_apk(base_apk, dex_dir, native, output):
    """Add DEX and extracted ARM64 executables to the resource APK."""
    shutil.copyfile(base_apk, output)
    with zipfile.ZipFile(output, "a", compression=zipfile.ZIP_DEFLATED) as archive:
        for dex in sorted(dex_dir.glob("*.dex")):
            archive.write(dex, dex.name)
        for library in native:
            info = zipfile.ZipInfo("lib/arm64-v8a/" + library.name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100755 << 16
            archive.writestr(info, library.read_bytes())


def create_keystore(build_dir, config):
    keystore = build_dir / "debug.keystore"
    # This is an intentionally local debug key. Pass its conventional password
    # through the subprocess environment, never command output or receipts.
    config["env"]["LOOPY_DEBUG_STORE_PASSWORD"] = "android"
    if not keystore.exists():
        run([config["tools"]["keytool"], "-genkeypair", "-noprompt", "-keystore", keystore,
             "-storepass:env", "LOOPY_DEBUG_STORE_PASSWORD", "-keypass:env", "LOOPY_DEBUG_STORE_PASSWORD",
             "-alias", "androiddebugkey", "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
             "-dname", "CN=Android Debug,O=Loopy Desktop,C=KR"], config["env"])
        keystore.chmod(0o600)
    return keystore


def compile_apk(config, manifest, sources, workspace, output, keystore,
                assets=None, resources=None, native=(), app_classes=None, hidden_classes=None, dependency_jars=()):
    if hidden_classes is None:
        raise BuildError("Compile-only Android ABI classpath is required")
    workspace.mkdir()
    classes, dex, generated = [workspace / name for name in ("classes", "dex", "generated")]
    for directory in (classes, dex, generated):
        directory.mkdir()
    tools, env = config["tools"], config["env"]
    resource_apk = workspace / "resources.apk"
    link = [tools["aapt2"], "link", "-o", resource_apk, "--manifest", manifest,
            "-I", config["jar"], "--java", generated, "--min-sdk-version", str(MIN_API),
            "--target-sdk-version", str(API), "--version-code", "1", "--version-name", "0.1",
            "--debug-mode"]
    if assets:
        link.extend(["-A", assets])
    if resources and resources.is_dir():
        compiled = workspace / "compiled-resources.zip"
        run([tools["aapt2"], "compile", "--dir", resources, "-o", compiled], env)
        link.append(compiled)
    run(link, env)
    classpath = android_hidden_stubs.classpath(config["jar"], hidden_classes, app_classes)
    if dependency_jars: classpath += os.pathsep + os.pathsep.join(map(str, dependency_jars))
    lambda_stubs = Path(tools["d8"]).parent / "core-lambda-stubs.jar"
    if not lambda_stubs.is_file():
        raise BuildError(f"Android lambda compilation stubs unavailable: {lambda_stubs}")
    bootclasspath = os.pathsep.join(map(str, (config["jar"], lambda_stubs)))
    java_sources = [*sources, *sorted(generated.rglob("*.java"))]
    run([tools["javac"], "-encoding", "UTF-8", "-source", "8", "-target", "8",
         "-Xlint:-options", "-bootclasspath", bootclasspath, "-classpath", classpath, "-d", classes, *java_sources], env)
    android_hidden_stubs.reject_packaged_stubs(classes)
    command = [tools["d8"], "--debug", "--min-api", str(MIN_API), "--lib", config["jar"],
               "--output", dex]
    command.extend(["--classpath", hidden_classes])
    if app_classes:
        command.extend(["--classpath", app_classes])
        for dependency in dependency_jars: command.extend(["--classpath", dependency])
    command.extend(sorted(classes.rglob("*.class")))
    if app_classes is None: command.extend(dependency_jars)
    run(command, env)
    if not (dex / "classes.dex").is_file():
        raise BuildError("DEX compilation produced no classes.dex")
    unaligned, aligned = workspace / "unaligned.apk", workspace / "aligned.apk"
    assemble_apk(resource_apk, dex, native, unaligned)
    # Full runtime assets are large. Release completed intermediate copies
    # before the next SDK tool writes another APK; final publication stays atomic.
    resource_apk.unlink()
    run([tools["zipalign"], "-f", "-P", "16", "4", unaligned, aligned], env)
    unaligned.unlink()
    run([tools["apksigner"], "sign", "--ks", keystore, "--ks-key-alias", "androiddebugkey",
         "--ks-pass", "env:LOOPY_DEBUG_STORE_PASSWORD", "--key-pass", "env:LOOPY_DEBUG_STORE_PASSWORD",
         "--out", output, aligned], env)
    run([tools["apksigner"], "verify", "--verbose", output], env)
    run([tools["zipalign"], "-c", "-P", "16", "4", output], env)
    aligned.unlink()
    return classes


def build(root, config, inputs):
    build_dir = root / "build"
    build_dir.mkdir(exist_ok=True)
    input_hashes = {input_name(root, path): sha256(path) for path in inputs["inputs"]}
    elf_verifier = Path(__file__).with_name("android_elf.py")
    elf_verifier_hash = sha256(elf_verifier)
    virgl_verifier = Path(__file__).with_name(Path(inputs["virgl_input_verifier"]).name)
    virgl_verifier_hash = sha256(virgl_verifier)
    wayland_verifier = Path(__file__).with_name(Path(inputs["wayland_host_input_verifier"]).name)
    wayland_verifier_hash = sha256(wayland_verifier)
    runtime_verifier = Path(inputs["runtime_input_verifier"]) if inputs.get("runtime_input_verifier") else None
    if runtime_verifier is not None and not runtime_verifier.is_absolute(): runtime_verifier = root / runtime_verifier
    runtime_verifier_hash = sha256(runtime_verifier) if runtime_verifier is not None else None
    versions = tool_versions(config)
    keystore = create_keystore(build_dir, config)
    with tempfile.TemporaryDirectory(prefix="android-build-", dir=build_dir) as temporary:
        workspace = Path(temporary)
        dependencies = shizuku_inputs.extract_jars(root, workspace)
        inside_id, inside_version = shizuku_inputs.build_identity(root, inputs["sources"])
        inside_source = workspace / "AndroidInsideBuild.java"
        inside_source.write_text('package dev.loopy.desktop;\npublic final class AndroidInsideBuild {\n'
            f' public static final String ID = "{inside_id}";\n public static final int VERSION = {inside_version};\n'
            ' private AndroidInsideBuild() {}\n}\n')
        hidden_classes = android_hidden_stubs.compile_stubs(root, config, workspace, run)
        assets = workspace / "assets"
        assets.mkdir()
        if (root / "android/assets").is_dir():
            shutil.copytree(root / "android/assets", assets, dirs_exist_ok=True)
        shutil.copyfile(inputs["rootfs"], assets / "rootfs.tar.gz")
        shutil.copyfile(root / "third_party/NOTICE.md", assets / "THIRD_PARTY_NOTICE.md")
        shizuku_inputs.stage_license_assets(root, assets)
        if inputs["zstd_license"]:
            shutil.copyfile(inputs["zstd_license"], assets / "ZSTD-LICENSE.txt")
        if inputs["terminal_lock"]:
            shutil.copyfile(inputs["terminal_lock"], assets / "terminal.lock.json")
        if inputs["desktop_lock"]:
            shutil.copyfile(inputs["desktop_lock"], assets / "desktop.lock.json")
        compat_receipt = root / "build/proot-compat/build-receipt.json"
        if compat_receipt in inputs["inputs"]:
            shutil.copyfile(compat_receipt, assets / "proot-compat-receipt.json")
        app = workspace / "loopy-desktop-debug.apk"
        classes = compile_apk(config, inputs["manifest"], [*inputs["sources"], inside_source], workspace / "app",
                              app, keystore, assets, root / "android/res", inputs["native"],
                              hidden_classes=hidden_classes, dependency_jars=dependencies)
        apks = {"app": app}
        if inputs["test_sources"]:
            test_apk = workspace / "loopy-desktop-test.apk"
            compile_apk(config, root / "android/TestManifest.xml", inputs["test_sources"],
                        workspace / "test", test_apk, keystore, app_classes=classes,
                        hidden_classes=hidden_classes, dependency_jars=dependencies)
            apks["test"] = test_apk
        current_inputs = require_inputs(root, inputs["rootfs"], inputs.get("cache_files_candidate"),
                                        inputs.get("virgl_candidate"), inputs.get("wayland_host_candidate"),
                                        inputs.get("runtime_candidate"))["inputs"]
        current_hashes = {input_name(root, path): sha256(path) for path in current_inputs}
        if current_hashes != input_hashes or sha256(elf_verifier) != elf_verifier_hash \
                or sha256(virgl_verifier) != virgl_verifier_hash or sha256(wayland_verifier) != wayland_verifier_hash \
                or (runtime_verifier is not None and sha256(runtime_verifier) != runtime_verifier_hash):
            raise BuildError("Build input changed during build; no APK or receipt published")
        try:
            runtime_entry = apk_entry(root, app, inputs.get("selected_runtime"))
        except ValueError as error:
            raise BuildError(str(error)) from error
        receipt = {"generated_at": datetime.now(timezone.utc).isoformat(), "min_sdk": MIN_API,
                   "target_sdk": API, "abi": "arm64-v8a", "build_tools": BUILD_TOOLS,
                   "android_inside_build_id": inside_id, "android_inside_service_version": inside_version,
                   "jdk": str(config["jdk"]), "sdk": str(config["sdk"]), "tools": versions,
                   "inputs": input_hashes, "builder_sha256": sha256(Path(__file__)),
                   "proot_input_verifier_sha256": sha256(Path(__file__).with_name("proot_inputs.py")),
                   "virgl_input_verifier": inputs["virgl_input_verifier"],
                   "virgl_input_verifier_sha256": virgl_verifier_hash,
                   "wayland_host_input_verifier": inputs["wayland_host_input_verifier"],
                   "wayland_host_input_verifier_sha256": wayland_verifier_hash,
                   "runtime_input_verifier": inputs.get("runtime_input_verifier"),
                   "runtime_input_verifier_sha256": runtime_verifier_hash,
                   "runtime_apk_entry": runtime_entry,
                   "zstd_input_verifier_sha256": sha256(Path(__file__).with_name("zstd_inputs.py")),
                   "native_elf_verifier_sha256": elf_verifier_hash,
                   "native_elf": {str(path.relative_to(root)): verify_android_elf(path.read_bytes())
                                  for path in inputs["native"]},
                   "rootfs": str(inputs["rootfs"].relative_to(root)),
                   "cache_files_candidate": inputs.get("cache_files_candidate"),
                   "virgl_candidate": inputs.get("virgl_candidate"),
                   "wayland_host_candidate": inputs.get("wayland_host_candidate"),
                   "runtime_candidate": inputs.get("runtime_candidate"),
                   "platform_sha256": sha256(config["jar"]),
            "core_lambda_stubs_sha256": sha256(Path(config["tools"]["d8"]).parent / "core-lambda-stubs.jar"), "apks": {}}
        for name, path in apks.items():
            output = build_dir / path.name
            receipt["apks"][name] = {"path": str(output), "sha256": sha256(path), "bytes": path.stat().st_size}
        receipt_path = workspace / "build-receipt.json"
        receipt_path.write_text(json.dumps(receipt, indent=2) + "\n")
        for path in apks.values():
            os.replace(path, build_dir / path.name)
        if "test" not in apks:
            (build_dir / "loopy-desktop-test.apk").unlink(missing_ok=True)
        os.replace(receipt_path, build_dir / "build-receipt.json")
    return receipt


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project-root", type=Path, default=ROOT)
    parser.add_argument("--sdk", type=Path)
    parser.add_argument("--jdk", type=Path)
    parser.add_argument("--rootfs", type=Path,
                        help="Rootfs archive inside project; relative paths resolve from project root")
    parser.add_argument("--cache-files-candidate", type=Path,
                        help="Matched JNI inside a separate project build/cache-files-* candidate")
    parser.add_argument("--virgl-candidate", type=Path,
                        help="Exact approved isolated VirGL context candidate inside project build/")
    parser.add_argument("--wayland-host-candidate", type=Path,
                        help="Exact approved isolated Wayland client-owner JNI candidate inside project build/")
    parser.add_argument("--runtime-candidate", type=Path,
                        help="Exact approved isolated runtime with full source and actual ARM process proof")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check-tools", action="store_true")
    mode.add_argument("--check-inputs", action="store_true")
    args = parser.parse_args()
    try:
        root = args.project_root.resolve()
        if args.check_tools:
            config = discover_tools(args.sdk, args.jdk)
            print(json.dumps(tool_versions(config), indent=2))
        else:
            inputs = require_inputs(root, args.rootfs, args.cache_files_candidate, args.virgl_candidate,
                                    args.wayland_host_candidate, args.runtime_candidate)
            if args.check_inputs:
                print(f"Build inputs ready: {len(inputs['inputs'])} files")
            else:
                receipt = build(root, discover_tools(args.sdk, args.jdk), inputs)
                for artifact in receipt["apks"].values():
                    print(f"Built {artifact['path']} (sha256 {artifact['sha256']})")
                print(f"Build receipt: {root / 'build/build-receipt.json'}")
        return 0
    except (BuildError, CompatError, OSError) as exc:
        print(f"Build error: {exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
