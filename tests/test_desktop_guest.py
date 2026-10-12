"""Pinned desktop closure, safe configuration and bounded image preparation."""

from __future__ import annotations

import base64
import contextlib
import gzip
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import importlib
import importlib.util
import io
import json
import os
from pathlib import Path
import sys
import tarfile
import tempfile
import threading
import unittest
from unittest.mock import patch
import urllib.request

from tools import prepare_guest as guest

try:
    desktop = importlib.import_module("tools.prepare_desktop")
except ModuleNotFoundError:
    desktop = None

PROGRAMS = ["sway", "swaymsg", "swaybar", "swaybg", "wmenu", "wmenu-run",
            "foot", "nvim", "btop", "yazi", "wl-copy", "wl-paste", "git", "python3", "wtype",
            "mousepad", "thunar", "dbus-run-session", "geany", "ssh", "scp", "sftp", "ssh-keygen", "remmina"]
BROWSER = "usr/libexec/webkit2gtk-4.1/MiniBrowser"

UI_PATH = Path(__file__).resolve().parents[1] / "guest/desktop/usr/local/lib/loopy/desktop_ui.py"
CLIP_PATH = UI_PATH.with_name("desktop_clipboard.py")
ACTION_PATH = UI_PATH.with_name("desktop_actions.py")


def load_helper(path):
    if not path.is_file():
        return None
    spec = importlib.util.spec_from_file_location(path.stem, path)
    module = importlib.util.module_from_spec(spec)
    old = sys.dont_write_bytecode
    try:
        sys.dont_write_bytecode = True
        spec.loader.exec_module(module)
    finally:
        sys.dont_write_bytecode = old
    return module


ui = load_helper(UI_PATH)
clip = load_helper(CLIP_PATH)
actions = load_helper(ACTION_PATH)


def archive_bytes(files):
    result = io.BytesIO()
    with tarfile.open(fileobj=result, mode="w") as archive:
        for name, data in files.items():
            entry = tarfile.TarInfo(name)
            entry.mode, entry.size = 0o755, len(data)
            archive.addfile(entry, io.BytesIO(data))
    return result.getvalue()


def signed_fixture(files):
    data = gzip.compress(archive_bytes(files), mtime=0)
    metadata = ("pkgname = desktop-fixture\npkgver = 1-r0\narch = aarch64\ndatahash = "
                + hashlib.sha256(data).hexdigest() + "\n").encode()
    control = gzip.compress(archive_bytes({".PKGINFO": metadata}), mtime=0)
    signature = gzip.compress(archive_bytes({".SIGN.RSA.fixture": b"signature"}), mtime=0)
    blob = signature + control + data
    package = {"name": "desktop-fixture", "version": "1-r0", "architecture": "aarch64",
               "repository": "community", "size_bytes": len(blob), "sha256": hashlib.sha256(blob).hexdigest(),
               "apk_checksum": "Q1" + base64.b64encode(hashlib.sha1(control).digest()).decode(),
               "url": guest.APK_BASE + "community/aarch64/desktop-fixture-1-r0.apk",
               "dependencies": [], "provides": [], "license": "MIT", "source": "fixture"}
    return blob, package


class DesktopGuestTests(unittest.TestCase):
    def setUp(self):
        self.assertIsNotNone(desktop, "The desktop rootfs preparer has not been implemented")
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name).resolve()

    def fixture(self, omit=None):
        files = {"usr/bin/" + name: b"fixture executable" for name in PROGRAMS if name != omit}
        if omit != "MiniBrowser":
            files[BROWSER] = b"fixture executable"
        files["bin/bash"] = b"fixture executable"
        blob, package = signed_fixture(files)
        workspace = self.directory / "workspace"
        base = workspace / "build/runtime/rootfs.tar.gz"
        base.parent.mkdir(parents=True)
        data = gzip.compress(archive_bytes({"./lib/apk/db/installed": b""}), mtime=0)
        base.write_bytes(data)
        lock = {"schema_version": 1, "requested": ["desktop-fixture"], "packages": [package],
                "base": {"sha256": hashlib.sha256(data).hexdigest(), "size_bytes": len(data)}}
        locked = workspace / "desktop.lock.json"
        locked.write_text(json.dumps(lock))
        config = workspace / "guest/desktop"
        executable = config / "usr/local/bin/loopy-desktop"
        executable.parent.mkdir(parents=True)
        executable.write_text("#!/bin/sh\nexec sway\n")
        executable.chmod(0o755)
        return blob, workspace, locked, config

    @contextlib.contextmanager
    def server(self, blob):
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                self.send_response(200)
                self.send_header("Content-Length", str(len(blob)))
                self.end_headers()
                self.wfile.write(blob)

            def log_message(self, *args):
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        original_open = urllib.request.OpenerDirector.open

        def fixture_open(opener, request, *args, **kwargs):
            response = original_open(opener, f"http://127.0.0.1:{server.server_port}/package.apk", *args, **kwargs)
            response.url = request.full_url
            return response

        try:
            with patch("urllib.request.OpenerDirector.open", new=fixture_open):
                yield
        finally:
            server.shutdown()
            server.server_close()
            thread.join()

    def prepare(self, workspace, lock, config, **kwargs):
        return desktop.prepare_desktop(self.directory / "desktop", workspace=workspace,
                                       lock_path=lock, config=config, **kwargs)

    def assert_missing_payload_preserves_previous_image(self, program):
        blob, workspace, lock, config = self.fixture(omit=program)
        output = self.directory / "desktop"
        output.mkdir()
        previous = output / "rootfs.tar.gz"
        previous.write_bytes(b"verified previous image")
        with self.server(blob), self.assertRaisesRegex(guest.GuestError, program):
            self.prepare(workspace, lock, config)
        self.assertEqual(previous.read_bytes(), b"verified previous image")

    def test_missing_sway_payload_fails_without_replacing_image(self):
        self.assert_missing_payload_preserves_previous_image("sway")

    def test_missing_minibrowser_payload_preserves_previous_image(self):
        self.assert_missing_payload_preserves_previous_image("MiniBrowser")

    def test_official_lock_contains_complete_desktop_and_terminal_packages(self):
        lock = desktop.load_desktop_lock()
        names = {item["name"] for item in lock["packages"]}
        self.assertTrue({"sway", "wlroots", "swaybar", "swaybg", "wmenu", "foot", "font-dejavu",
                         "neovim", "btop", "yazi", "wl-clipboard", "eudev-libs"} <= names)
        terminal = guest.load_lock()
        pinned = {item["name"]: item for item in lock["packages"]}
        for item in terminal["packages"]:
            self.assertEqual(pinned[item["name"]], item)

    def test_product_lock_has_developer_tools_and_unicode_input(self):
        names = {p["name"] for p in desktop.load_desktop_lock()["packages"]}
        self.assertTrue({"bash", "git", "python3", "wtype", "font-noto-cjk", "mousepad", "thunar", "dbus"} <= names)

    def test_product_lock_has_native_wayland_browser_and_graphical_ide(self):
        lock = desktop.load_desktop_lock()
        names = {p["name"] for p in lock["packages"]}
        self.assertTrue({"webkit2gtk-4.1", "geany"} <= names)
        self.assertTrue({"webkit2gtk-4.1", "geany"} <= set(lock["requested"]))
        self.assertNotIn("firefox-esr", names)
        self.assertNotIn("code-server", names)
        self.assertNotIn("code-oss", names)
        self.assertLess(next(p["size_bytes"] for p in lock["packages"] if p["name"] == "webkit2gtk-4.1"),
                        desktop.MAX_COMPRESSED)

    def test_minimum_version_dependencies_reuse_sufficient_pinned_base(self):
        records = [{"P": "python3", "V": "3.12.15-r0", "D": "libssl3>=3.3.0"}]
        base = [{"P": "libssl3", "V": "3.5.8-r0"}]
        self.assertTrue(hasattr(desktop, "resolve_desktop"), "Desktop minimum-version resolution is missing")
        self.assertEqual([p["P"] for p in desktop.resolve_desktop(records, base, ["python3"])], ["python3"])
        with self.assertRaisesRegex(guest.GuestError, "minimum"):
            desktop.resolve_desktop(records, [{"P": "libssl3", "V": "3.2.0-r0"}], ["python3"])
        records.append({"P": "unused", "V": "1-r0", "D": "missing>=99.0"})
        self.assertEqual([p["P"] for p in desktop.resolve_desktop(records, base, ["python3"])], ["python3"])

    def test_explicit_large_archive_limit_preserves_terminal_default(self):
        compressed = gzip.compress(b"123456789", mtime=0)
        with self.assertRaises(guest.GuestError):
            guest.gzip_members(compressed, max_tar=8)
        self.assertEqual(guest.gzip_members(compressed, max_tar=9)[0][1], b"123456789")
        self.assertEqual(guest.MAX_COMPRESSED, 16 * 1024 * 1024)
        self.assertEqual(guest.MAX_TAR, 128 * 1024 * 1024)
        with self.assertRaisesRegex(guest.GuestError, "bounded package size"):
            guest.load_lock(desktop.LOCK_PATH)

    def test_config_provenance_and_offline_rebuild_are_deterministic(self):
        blob, workspace, lock, config = self.fixture()
        with self.server(blob):
            first = self.prepare(workspace, lock, config)
        with patch("urllib.request.OpenerDirector.open", side_effect=AssertionError("unexpected network")):
            second = self.prepare(workspace, lock, config)
        self.assertEqual(first["sha256"], second["sha256"])
        self.assertEqual(first["desktop_lock_sha256"], hashlib.sha256(lock.read_bytes()).hexdigest())
        self.assertEqual(first["config"]["files"][0]["path"], "usr/local/bin/loopy-desktop")
        with tarfile.open(first["rootfs"]) as archive:
            self.assertTrue(archive.getmember("usr/bin/sway").isfile())
            self.assertEqual(archive.getmember("usr/local/bin/loopy-desktop").mode, 0o755)
            self.assertTrue(archive.getmember("usr/share/loopy/desktop.lock.json").isfile())
            self.assertTrue(archive.getmember("usr/share/loopy/desktop-config.json").isfile())

    def test_changed_config_updates_image_and_config_hash(self):
        blob, workspace, lock, config = self.fixture()
        with self.server(blob):
            first = self.prepare(workspace, lock, config)
        (config / "usr/local/bin/loopy-desktop").write_text("#!/bin/sh\nexec sway -d\n")
        second = self.prepare(workspace, lock, config)
        self.assertNotEqual(first["sha256"], second["sha256"])
        self.assertNotEqual(first["config"]["sha256"], second["config"]["sha256"])

    def test_lock_provenance_uses_the_snapshot_embedded_in_the_image(self):
        blob, workspace, lock, config = self.fixture()
        original_bytes = lock.read_bytes()
        original_fetch = guest.fetch_package

        def change_lock_then_fetch(package, directory, **kwargs):
            lock.write_bytes(original_bytes + b"\n")
            return original_fetch(package, directory, **kwargs)

        with self.server(blob), patch.object(guest, "fetch_package", new=change_lock_then_fetch):
            receipt = self.prepare(workspace, lock, config)
        self.assertEqual(receipt["desktop_lock_sha256"], hashlib.sha256(original_bytes).hexdigest())
        with tarfile.open(receipt["rootfs"]) as archive:
            embedded = json.load(archive.extractfile("usr/share/loopy/desktop.lock.json"))
        self.assertEqual(embedded, json.loads(original_bytes))

    def test_config_symlink_and_missing_directory_fail_before_download(self):
        blob, workspace, lock, config = self.fixture()
        (config / "secret").symlink_to(workspace / "desktop.lock.json")
        with patch("urllib.request.OpenerDirector.open", side_effect=AssertionError("unexpected network")):
            with self.assertRaisesRegex(guest.GuestError, "symlink"):
                self.prepare(workspace, lock, config)
            with self.assertRaisesRegex(guest.GuestError, "config"):
                self.prepare(workspace, lock, workspace / "absent")

    def test_configuration_payload_excludes_host_bytecode_caches(self):
        _, _, _, config = self.fixture()
        cache = config / "usr/local/lib/loopy/__pycache__/helper.cpython-314.pyc"
        cache.parent.mkdir(parents=True)
        cache.write_bytes(b"host-only cache")
        _, manifest = desktop.config_archive(config)
        self.assertEqual([f["path"] for f in manifest["files"]], ["usr/local/bin/loopy-desktop"])

    def test_rootfs_size_and_entry_limits_fail_before_replacing_image(self):
        blob, workspace, lock, config = self.fixture()
        with self.server(blob), self.assertRaisesRegex(guest.GuestError, "size limit"):
            self.prepare(workspace, lock, config, max_rootfs_bytes=1)
        self.assertFalse((self.directory / "desktop/rootfs.tar.gz").exists())
        with self.assertRaisesRegex(guest.GuestError, "entry limit"):
            self.prepare(workspace, lock, config, max_entries=1)

    def test_invalid_package_provenance_and_extra_closure_are_rejected(self):
        blob, workspace, lock, config = self.fixture()
        metadata = json.loads(lock.read_text())
        metadata["packages"][0]["url"] = "https://example.org/arbitrary.apk"
        lock.write_text(json.dumps(metadata))
        with self.assertRaisesRegex(guest.GuestError, "HTTPS"):
            self.prepare(workspace, lock, config)
        metadata["packages"][0]["url"] = guest.APK_BASE + "community/aarch64/desktop-fixture-1-r0.apk"
        metadata["requested"] = []
        lock.write_text(json.dumps(metadata))
        with self.assertRaisesRegex(guest.GuestError, "closure"):
            self.prepare(workspace, lock, config)

    def test_android_launch_requests_accept_only_catalogued_components(self):
        self.assertIsNotNone(ui, "The desktop application menu has not been implemented")
        token = "12345678-1234-1234-1234-123456789abc"
        (self.directory / ("apps-" + token + ".tsv")).write_text("dev.example/.Main\tExample\ninvalid;command\tUnsafe\n")
        entries = ui.android_entries(self.directory, token)
        self.assertEqual([(e["label"], e["component"]) for e in entries], [("Android · Example", "dev.example/.Main")])
        ui.write_request(self.directory, token, "launch", "dev.example/.Main")
        self.assertEqual((self.directory / ("request-" + token)).read_text(), "launch\tdev.example/.Main\n")
        with self.assertRaises(ValueError):
            ui.write_request(self.directory, token, "launch", "dev.other/.Main")
        with self.assertRaises(ValueError):
            ui.write_request(self.directory, "../escape", "browser")
        with self.assertRaises(ValueError):
            ui.write_request(self.directory, token, "eval", "id")

    def test_window_switcher_uses_actual_sway_leaf_ids(self):
        self.assertIsNotNone(ui, "The desktop window switcher has not been implemented")
        tree = {"type": "root", "nodes": [{"type": "workspace", "name": "2", "nodes": [
            {"type": "con", "id": 41, "app_id": "foot", "name": "Editor", "nodes": []}],
            "floating_nodes": [{"type": "con", "id": 42, "app_id": "files", "name": "Files\nInjected", "nodes": []}]}]}
        windows = ui.window_entries(tree)
        self.assertEqual([e["id"] for e in windows], [41, 42])
        self.assertTrue(all("\n" not in e["label"] for e in windows))
        self.assertEqual(ui.focus_command(41), "[con_id=41] focus")
        with self.assertRaises(ValueError):
            ui.focus_command("41]; exec bad")

    def test_editor_and_files_launch_graphical_programs_and_keep_cli_tools_separate(self):
        self.assertIsNotNone(ui, "The desktop application menu has not been implemented")
        self.assertTrue(hasattr(ui, "application_command"), "Graphical application commands have not been implemented")
        self.assertEqual(ui.application_command("editor", self.directory), ["mousepad", "--disable-server"])
        self.assertEqual(ui.application_command("files", self.directory)[0], "thunar")
        self.assertEqual(ui.application_command("code", self.directory)[-1], "nvim")
        self.assertEqual(ui.application_command("cli-files", self.directory)[-2], "yazi")
        self.assertEqual(ui.application_command("browser", self.directory), ["/usr/local/bin/loopy-browser"])
        self.assertEqual(ui.application_command("code-ide", self.directory), ["geany", str(self.directory / "Projects/hello.py")])
        with self.assertRaises(ValueError):
            ui.application_command("arbitrary-shell", self.directory)

    def test_installed_desktop_entries_use_argv_and_ignore_shell_wrappers(self):
        apps, binaries = self.directory / "applications", self.directory / "bin"
        apps.mkdir()
        binaries.mkdir()
        for name in ("geany", "sh"):
            program = binaries / name
            program.write_text("#!/bin/sh\nexit 0\n")
            program.chmod(0o755)
        (apps / "geany.desktop").write_text("[Desktop Entry]\nType=Application\nName=Code IDE\nExec=geany --new-instance %F\n")
        (apps / "unsafe.desktop").write_text("[Desktop Entry]\nType=Application\nName=Unsafe\nExec=sh -c 'touch /tmp/unsafe'\n")
        (apps / "embedded.desktop").write_text("[Desktop Entry]\nType=Application\nName=Embedded\nExec=geany --file=%f\n")
        self.assertEqual(ui.installed_applications(apps, binaries),
                         [{"label": "Code IDE", "argv": [str(binaries / "geany"), "--new-instance"]}])

    def test_persistent_home_replaces_only_known_default_and_creates_missing_sample(self):
        product_defaults = Path(__file__).resolve().parents[1] / "guest/desktop/usr/share/loopy/defaults"
        product_root = Path(__file__).resolve().parents[1] / "guest/desktop/root"
        self.assertEqual((product_defaults / "sway/config").read_bytes(), (product_root / ".config/sway/config").read_bytes())
        self.assertEqual((product_defaults / "Projects/hello.py").read_bytes(), (product_root / "Projects/hello.py").read_bytes())
        home, defaults = self.directory / "home", self.directory / "defaults"
        (home / ".config/sway").mkdir(parents=True)
        (defaults / "sway").mkdir(parents=True)
        (defaults / "Projects").mkdir()
        old = b"old shipped config\n"
        config = home / ".config/sway/config"
        config.write_bytes(old)
        (defaults / "sway/config").write_bytes(b"new shipped config\n")
        (defaults / "Projects/hello.py").write_bytes(b"print('example')\n")
        ui.initialize_defaults(home, defaults, {hashlib.sha256(old).hexdigest()})
        self.assertEqual(config.read_bytes(), b"new shipped config\n")
        self.assertEqual((home / "Projects/hello.py").read_bytes(), b"print('example')\n")
        config.write_bytes(b"user config\n")
        (home / "Projects/hello.py").write_bytes(b"private code\n")
        ui.initialize_defaults(home, defaults, {hashlib.sha256(old).hexdigest()})
        self.assertEqual(config.read_bytes(), b"user config\n")
        self.assertEqual((home / "Projects/hello.py").read_bytes(), b"private code\n")

    def test_theme_tokens_update_generated_configs_without_overwriting_user_settings(self):
        self.assertIsNotNone(ui, "Desktop theme settings have not been implemented")
        themes = {"slate": {key: "112233" for key in ui.COLOR_ROLES},
                  "light": {key: "ddeeff" for key in ui.COLOR_ROLES}}
        base = self.directory / ".config/foot/foot.ini"
        base.parent.mkdir(parents=True)
        base.write_text("[main]\nfont=Custom Mono:size=15\n")
        user = self.directory / ".config/sway/user.conf"
        user.parent.mkdir(parents=True)
        user.write_text("gaps inner 13\n")
        ui.apply_theme("light", self.directory, themes)
        self.assertEqual(user.read_text(), "gaps inner 13\n")
        self.assertEqual(base.read_text(), "[main]\nfont=Custom Mono:size=15\n")
        self.assertIn("Custom Mono:size=15", (self.directory / ".config/loopy/foot.ini").read_text())
        self.assertIn("set $background #ddeeff", (self.directory / ".config/loopy/theme").read_text())
        self.assertEqual(json.loads((self.directory / ".config/loopy/preferences.json").read_text())["theme"], "light")
        with self.assertRaises(ValueError):
            ui.apply_theme("arbitrary", self.directory, themes)

    def test_launcher_uses_selected_theme_without_running_typed_menu_commands(self):
        result = type("Result", (), {"stdout": "typed; unsafe", "returncode": 0})()
        themes = {"forest": {key: "123456" for key in ui.COLOR_ROLES}}
        theme_file = self.directory / "themes.json"
        theme_file.write_text(json.dumps(themes))
        with patch.object(ui, "HOME", self.directory), patch.object(ui, "THEMES", theme_file):
            ui.apply_theme("forest", self.directory, themes)
            with patch.object(ui.subprocess, "run", return_value=result) as run:
                self.assertIsNone(ui.choose([{"label": "Editor"}], "Apps"))
            arguments = run.call_args.args[0]
            self.assertIn("-N", arguments)
            self.assertEqual(arguments[arguments.index("-N") + 1], "123456")
            self.assertIn("-l", arguments)

    def test_clipboard_records_are_bounded_atomic_and_clearable(self):
        self.assertIsNotNone(clip, "The inner desktop clipboard exporter has not been implemented")
        path = self.directory / "clip-guest-session"
        self.assertTrue(clip.publish(path, "한글".encode()))
        self.assertEqual(clip.read_text(path), "한글")
        self.assertTrue(clip.publish(path, "한글".encode()))
        self.assertFalse(clip.publish(path, b"x" * 65537))
        self.assertEqual(clip.read_text(path), "한글")
        self.assertTrue(clip.publish(path, b""))
        self.assertEqual(clip.read_text(path), "")
        path.unlink()
        path.symlink_to(self.directory / "outside")
        with self.assertRaises(ValueError):
            clip.publish(path, b"unsafe")

    def test_action_jobs_preserve_unicode_as_arguments_and_reject_untrusted_commands(self):
        self.assertIsNotNone(actions, "The persistent desktop action worker has not been implemented")
        job = {"action": "input", "text": "한글; $(touch /tmp/unsafe)", "backspaces": 2}
        with patch.object(actions.loopy_input, "inject") as inject:
            actions.execute(job)
            inject.assert_called_once_with(text="한글; $(touch /tmp/unsafe)", backspaces=2)
        for app in ("browser", "code-ide", "code", "cli-files"):
            self.assertEqual(actions.validate_command({"action": "launch", "app": app})["app"], app)
        invalid = [{"action": "input", "text": "x" * 4097, "backspaces": 0},
                   {"action": "input", "text": "ok", "backspaces": 65},
                   {"action": "launch", "app": "sh -c unsafe"},
                   {"action": "workspace", "target": "1; exec unsafe"},
                   {"action": "modifier", "name": "CTRL"},
                   {"action": "theme", "name": "arbitrary"}]
        for item in invalid:
            with self.assertRaises(ValueError):
                actions.validate_command(item)

    def test_action_queue_orders_jobs_and_survives_invalid_files_without_leaking_text(self):
        token = "12345678-1234-1234-1234-123456789abc"
        prefix = "command-" + token + "-"
        (self.directory / (prefix + "0000000000000001.json")).mkdir()
        second = self.directory / (prefix + "0000000000000002.json")
        tenth = self.directory / (prefix + "0000000000000010.json")
        second.write_text(json.dumps({"action": "input", "text": "second", "backspaces": 0}))
        tenth.write_text(json.dumps({"action": "input", "text": "tenth", "backspaces": 0}))
        bad = self.directory / (prefix + "0000000000000011.json")
        bad.write_text("invalid private text")
        stale = self.directory / "command-87654321-4321-4321-4321-cba987654321-0000000000000003.json"
        stale.write_text("another session")
        recorded = []
        with patch.object(actions, "execute", side_effect=lambda job: recorded.append(job["text"])):
            actions.consume(self.directory, token)
        self.assertEqual(recorded, ["second", "tenth"])
        self.assertFalse(second.exists() or tenth.exists() or bad.exists())
        self.assertTrue(stale.exists())
        error = (self.directory / ("error-" + token + ".log")).read_text()
        self.assertNotIn("private text", error)
        self.assertLessEqual(len(error.encode()), 2048)

    def test_status_reads_only_the_bounded_session_language_and_current_modifier(self):
        token = "12345678-1234-1234-1234-123456789abc"
        self.assertTrue(hasattr(ui, "status_text"), "The status line language indicator is missing")
        language = self.directory / ("language-" + token)
        language.write_text("한\n")
        ui.set_modifier("META", self.directory)
        text = ui.status_text(self.directory, token, self.directory, "12:34")
        self.assertIn("한", text)
        self.assertIn("Meta+Space", text)
        language.write_text("EN\nunsafe\n" + "x" * 32)
        text = ui.status_text(self.directory, token, self.directory, "12:34")
        self.assertIn("EN", text)
        self.assertNotIn("unsafe", text)
        language.unlink()
        language.symlink_to(self.directory / "outside-language")
        self.assertIn("EN", ui.status_text(self.directory, token, self.directory, "12:34"))

    def test_both_watchers_use_the_busybox_applet_when_no_standalone_inotifyd_exists(self):
        token = "12345678-1234-1234-1234-123456789abc"
        class Process:
            def __init__(self):
                self.stdout, self.stopped = io.StringIO(""), False
            def poll(self):
                return 0 if self.stopped else None
            def terminate(self):
                self.stopped = True
            def wait(self, timeout=None):
                return 0

        for helper in (actions, clip):
            with self.subTest(worker=helper.__name__):
                calls, processes = [], []
                def popen(argv, **kwargs):
                    if argv[0] == "inotifyd":
                        raise FileNotFoundError("Pinned rootfs has no standalone inotifyd")
                    calls.append(argv)
                    process = Process()
                    processes.append(process)
                    return process
                with patch.object(helper.subprocess, "Popen", side_effect=popen), patch.object(helper.signal, "signal"), \
                     patch.dict(os.environ, {"LOOPY_SESSION": token}), patch.object(actions.ui, "IPC", self.directory), \
                     patch.object(clip, "paths", return_value=(self.directory / "android", self.directory / "guest")):
                    helper.watch()
                self.assertIn(["/bin/busybox", "inotifyd", "-", str(self.directory) + ":yw"], calls)
                self.assertTrue(all(process.stopped for process in processes))


if __name__ == "__main__":
    unittest.main()
