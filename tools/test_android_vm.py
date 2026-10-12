#!/usr/bin/env python3
"""Install and exercise the exact app APK on an explicitly selected Android VM."""
import argparse
import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
IMMERSIVE_SETTING = "immersive_mode_confirmations"
CASE_NAME = re.compile(r"[A-Za-z][A-Za-z0-9]{0,79}\Z")
EXPECTED_CASES = {
    "terminal": frozenset((
        "executesRealLinux", "supportsGuestWorkingDirectory", "preservesNonzeroExit",
        "timesOutAndCanRunAgain", "boundsOutputWithoutBlocking", "displaysRealLinuxTerminal",
        "keyboardReachesGuest", "clipboardReachesLinuxAndAndroid", "stopsAndReopensSurface",
        "scrollChangesDisplayedTerminalPixels", "surfaceDestructionAndCreationRetainsTerminal",
        "repeatedLaunchRestoresKeyboardFocus", "closeReapsDetachedGuestAndPreservesOtherSession",
        "noGuestProcessesRemainAfterUiTests",
    )),
    "desktop": frozenset((
        "portableShellStartsWithNativePreparedCache", "desktopTerminalAcceptsInputAfterStartup",
        "desktopPackagesAvailable", "displaysRealWaylandDesktop", "desktopKeyboardCreatesTiledWindows",
        "desktopKeyboardSwitchesWorkspaces", "desktopLauncherStartsEditor",
        "desktopResizesWithoutRestartingApps", "desktopRapidSwitchKeepsNewSessionIpc",
        "desktopStopsWithoutGuestProcesses", "serviceDeclaresPreDispatchKeyCapability",
        "capturedChordRemainsBalancedAcrossFocusLoss", "unhandledAndOtherDeviceKeysPassThrough",
        "keepsGuestAcrossActivityRecreation", "desktopClipboardRoundTrip", "desktopUnicodeInput",
        "linuxBrowserLoadsAndEditsWebPage", "guiCodeEditorSavesSharedFile",
        "linuxBrowserOpensHttpsSite",
        "genericTouchpadTapNavigatesLinuxGui", "capturedTouchpadScrollsLinuxBrowser",
        "batchedCapturedMouseMovesLinuxPointer",
        "gpuComposesDesktopAndSurvivesSurfaceReplacement", "emergencyChordReturnsControlsWithoutStoppingLinux",
        "permissionPanelReopensFromSettingsAndKeepsSession",
        "homeRoleCandidateIsRegistered", "guestExitShowsExplicitRecovery",
        "displayFailureReturnsControlsAndPreservesLinux", "queuedRecoveryRestoresFullscreen",
        "failedOmarchyPreparationKeepsCurrentDesktop",
        "emergencyExitSurvivesAutomaticDeviceRefresh",
        "guestGraphicsSelectsVerifiedSoftware", "guestOpenGlPixelsReachDesktop",
        "graphicsDiagnosticsRejectForeignIdentity",
        "virglServerProbeAndShutdown", "guestVirglWindowUsesVerifiedProxyOrFallback",
        "guestGlFailureShowsCairoFallback",
        "launcherStartsNativeWaylandDesktop", "focusedKeyboardWritesExactWaylandCommand",
        "touchMenuAndNarrowControlsKeepLinuxSession", "linuxFocusBlocksHomeAndEmergencyKeepsGuest", "linuxFocusTouchStopCompletesAfterUnpin",
                "remoteMenuOpensNativeWaylandConnectionWindow", "sshClientExchangesAuthenticatedLoopbackWitness", "remoteVncDisplaysPixelsAndReturnsNativeInput",
                "displayScaleAndSoftKeyboardKeepLinuxSession", "emergencyReleaseSurvivesRealRecreation", "imeCompositionDeletionAndLargePasteStayOrdered",
                "touchscreenClickScrollAndRightTapReachLinuxBrowser", "sharedFilesRoundTripThroughContentResolver",
                "sharedFilesRejectsInvalidDocumentRoutes", "androidCatalogLaunchKeepsDesktopTaskIndependent",
    )),
    "termux": frozenset(("nativeCommandStartsRealX11AndWindowManager", "nativeKeyboardCreatesWindowAndWritesFile",
        "nativeUnicodeClipboardReachesTerminal", "nativeMouseFocusesTiledWindowAndScrolls", "nativeInputPresetRestoresAndReopensThroughControls", "nativeStopReapsOwnedSession")),
}


def run(command, timeout=60):
    result = subprocess.run(command, text=True, capture_output=True, timeout=timeout)
    return {"command": command, "exit_code": result.returncode,
            "stdout": result.stdout, "stderr": result.stderr}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def read_immersive_setting(base, steps, namespace="secure", key=IMMERSIVE_SETTING):
    step = run(base + ["shell", "settings", "get", namespace, key], 10)
    steps.append(step)
    if step["exit_code"] != 0:
        raise RuntimeError("VM 몰입 모드 확인 설정을 읽지 못했습니다: " + step["stderr"])
    value = step["stdout"]
    if value.endswith("\n"):
        value = value[:-1]
    if value.endswith("\r"):
        value = value[:-1]
    if value == "null":
        return None
    if len(value.encode("utf-8")) > 128 or "\x00" in value or "\n" in value or "\r" in value:
        raise RuntimeError("VM 설정의 기존 값이 안전한 복원 범위를 벗어났습니다.")
    return value


def write_immersive_setting(base, value, steps, namespace="secure", key=IMMERSIVE_SETTING):
    if value is None:
        command = "settings delete " + namespace + " " + key
    else:
        command = "settings put " + namespace + " " + key + " " + shlex.quote(value)
    step = run(base + ["shell", command], 10)
    steps.append(step)
    if step["exit_code"] != 0:
        raise RuntimeError("VM 몰입 모드 확인 설정을 변경하지 못했습니다: " + step["stderr"])


def main():
    parser = argparse.ArgumentParser(description="일반 APK의 Linux 실행을 VM에서 검사합니다.")
    parser.add_argument("--serial", required=True)
    sdk = Path(os.environ.get("ANDROID_SDK_ROOT", Path.home() / "Library/Android/sdk"))
    parser.add_argument("--adb", default=str(sdk / "platform-tools/adb"))
    parser.add_argument("--output", type=Path)
    parser.add_argument("--suite", choices=("terminal", "desktop", "termux"), default="desktop")
    parser.add_argument("--ssh-fixture-endpoint", type=Path, help="소유 loopback SSH 시험 서버의 endpoint.json")
    parser.add_argument("--case", help="단일 Instrumentation 테스트 메서드 이름")
    args = parser.parse_args()
    try:
        if args.case is not None and not CASE_NAME.fullmatch(args.case):
            raise ValueError("case 이름은 영문자로 시작하는 영숫자 1~80자여야 합니다.")
        if not args.serial.strip() or args.serial.startswith("-"):
            raise ValueError("serial 하나를 명시해야 합니다.")
        base = [args.adb, "-s", args.serial]
        state = run(base + ["get-state"], 10)
        if state["exit_code"] != 0 or state["stdout"].strip() != "device":
            raise ValueError("기기를 사용할 수 없습니다: " + (state["stdout"] + state["stderr"]).strip())
        qemu = run(base + ["shell", "getprop", "ro.kernel.qemu"], 10)
        if qemu["exit_code"] != 0 or qemu["stdout"].strip() != "1":
            raise ValueError("이 설치·실행 검사는 VM 전용입니다. 실기기는 변경하지 않습니다.")
        apk = ROOT / "build/loopy-desktop-debug.apk"
        tests = ROOT / "build/loopy-desktop-test.apk"
        build_receipt = ROOT / "build/build-receipt.json"
        for path in (apk, tests, build_receipt):
            if not path.is_file():
                raise ValueError("빌드 파일이 없습니다. 먼저 dev/build를 실행하세요: " + str(path))
        recorded_build = json.loads(build_receipt.read_text())
        artifact_hashes = {"app": digest(apk), "test": digest(tests)}
        for name, actual in artifact_hashes.items():
            expected = recorded_build.get("apks", {}).get(name, {}).get("sha256")
            if actual != expected:
                raise ValueError("APK 해시가 빌드 영수증과 다릅니다. 다시 빌드하세요: " + name)
        output = args.output or ROOT / "docs/validation" / datetime.now().strftime("%Y-%m-%d-app-vm-%H%M%S")
        if output.exists():
            raise ValueError("기존 결과를 덮어쓰지 않습니다: " + str(output))
        output.mkdir(parents=True)
        receipt = {"started_at": datetime.now(timezone.utc).isoformat(), "serial": args.serial,
                   "context": "Android VM, app instrumentation UID", "apk_sha256": artifact_hashes["app"],
                   "test_apk_sha256": artifact_hashes["test"], "suite": args.suite,
                   "case": args.case, "status": "running", "steps": []}
        vm_setup = {"setting": "secure/" + IMMERSIVE_SETTING, "target": "confirmed",
                    "original": None, "snapshot_read": False, "write_attempted": False, "verified": False,
                    "restored": None, "steps": []}
        receipt["vm_setup"] = vm_setup
        pin_setup = {"setting": "system/lock_to_app_enabled", "original": None, "snapshot_read": False,
                     "write_attempted": False, "restored": None, "steps": [],
                     "scope": "owned VM test preparation; product uses user Android settings"}
        receipt["screen_pin_setup"] = pin_setup
        (output / "build-receipt.json").write_bytes(build_receipt.read_bytes())
        error = None
        fixture = None
        endpoint_path = args.ssh_fixture_endpoint
        try:
            if endpoint_path is None and args.suite == "desktop" and args.case in (None, "sshClientExchangesAuthenticatedLoopbackWitness"):
                from vm_ssh_fixture import SshFixture
                fixture = SshFixture(ROOT, base, output)
                endpoint_path = fixture.start()
            original = read_immersive_setting(base, vm_setup["steps"])
            vm_setup["original"] = original
            vm_setup["snapshot_read"] = True
            if original != "confirmed":
                vm_setup["write_attempted"] = True
                write_immersive_setting(base, "confirmed", vm_setup["steps"])
                if read_immersive_setting(base, vm_setup["steps"]) != "confirmed":
                    raise RuntimeError("VM 몰입 모드 확인 설정의 변경 값을 확인하지 못했습니다.")
            vm_setup["verified"] = True
            if args.suite == "desktop" and args.case in (None, "linuxFocusBlocksHomeAndEmergencyKeepsGuest", "linuxFocusTouchStopCompletesAfterUnpin"):
                pin_original = read_immersive_setting(base, pin_setup["steps"], "system", "lock_to_app_enabled")
                if pin_original not in (None, "0", "1"):
                    raise ValueError("VM 화면 고정 설정의 기존 값이 예상 범위를 벗어났습니다.")
                pin_setup.update(original=pin_original, snapshot_read=True)
                if pin_original != "1":
                    pin_setup["write_attempted"] = True
                    write_immersive_setting(base, "1", pin_setup["steps"], "system", "lock_to_app_enabled")
                    if read_immersive_setting(base, pin_setup["steps"], "system", "lock_to_app_enabled") != "1":
                        raise RuntimeError("VM 화면 고정 설정이 적용되지 않았습니다.")
            for command in (base + ["install", "-r", str(apk)], base + ["install", "-r", str(tests)]):
                step = run(command)
                receipt["steps"].append(step)
                if step["exit_code"] != 0 or "Success" not in step["stdout"]:
                    raise RuntimeError("APK 설치 실패: " + step["stdout"] + step["stderr"])
            context = run(base + ["shell", "getprop"], 15)
            # A fresh VM has no user profile, but keep only platform identity fields.
            platform_lines = [line for line in context["stdout"].splitlines() if re.match(
                r"\[(ro\.build\.(version\.(release|sdk)|fingerprint)|ro\.product\.cpu\.abi|ro\.kernel\.qemu)\]", line)]
            receipt["platform"] = platform_lines
            instrument = base + ["shell", "am", "instrument", "-w", "-r", "-e", "suite", args.suite]
            if args.case is not None:
                instrument += ["-e", "case", args.case]
            if endpoint_path:
                endpoint = json.loads(endpoint_path.read_text())
                if (endpoint.get("host") != "127.0.0.1" or endpoint.get("user") != "loopy-fixture"
                    or not isinstance(endpoint.get("port"), int) or not 1024 <= endpoint["port"] <= 65535
                    or not re.fullmatch(r"[0-9a-f]{32}", endpoint.get("nonce", ""))
                    or not re.fullmatch(r"ssh-rsa [A-Za-z0-9+/]{200,1024}={0,2}", endpoint.get("public_key", ""))):
                    raise ValueError("소유 loopback SSH fixture 정보가 잘못되었습니다.")
                for key, value in {"port": str(endpoint["port"]), "key": endpoint["public_key"], "nonce": endpoint["nonce"]}.items():
                    instrument += ["-e", "ssh_fixture_" + key, value]
            instrument.append("dev.loopy.desktop.test/dev.loopy.desktop.TestRunner")
            # ADB shell joins arguments; quote the public key's space explicitly.
            instrument = base + ["shell", shlex.join(instrument[len(base) + 1:])]
            step = run(instrument, 1200)
            receipt["steps"].append(step)
            (output / "instrumentation.txt").write_text(step["stdout"] + step["stderr"])
            match = re.search(r"^INSTRUMENTATION_RESULT: report=(.+)$", step["stdout"], re.MULTILINE)
            if not match:
                raise RuntimeError("앱 테스트 결과가 없습니다.")
            report = json.loads(match.group(1))
            receipt["app_report"] = report
            if step["exit_code"] != 0 or report.get("uid", 0) < 10000:
                raise RuntimeError("일반 앱 UID 실행을 확인하지 못했습니다.")
            cases = report.get("tests", [])
            names = [item.get("name") for item in cases]
            expected = [args.case] if args.case is not None else EXPECTED_CASES[args.suite]
            passed = (len(cases) == len(expected) and set(names) == set(expected)
                      and report.get("failures") == 0
                      and all(item.get("passed") is True for item in cases))
            receipt["status"] = "passed" if passed else "failed"
        except Exception as caught:
            receipt["status"] = "failed"
            receipt["error"] = str(caught)
            error = caught
        finally:
            if pin_setup["write_attempted"]:
                try:
                    write_immersive_setting(base, pin_setup["original"], pin_setup["steps"], "system", "lock_to_app_enabled")
                    pin_setup["restored"] = read_immersive_setting(base, pin_setup["steps"], "system", "lock_to_app_enabled") == pin_setup["original"]
                    if not pin_setup["restored"]:
                        raise RuntimeError("VM 화면 고정 설정을 복원하지 못했습니다.")
                except Exception as pin_error:
                    receipt["status"] = "failed"
                    receipt["screen_pin_restore_error"] = str(pin_error)
                    error = pin_error
            else:
                pin_setup["restored"] = True if pin_setup["snapshot_read"] else None
            if fixture is not None:
                try:
                    cleanup = fixture.close()
                    receipt["ssh_fixture"] = cleanup
                    if cleanup.get("status") != "complete":
                        raise RuntimeError("소유 SSH 시험 fixture 정리가 확인되지 않았습니다.")
                except Exception as fixture_error:
                    receipt["status"] = "failed"
                    receipt["ssh_fixture_cleanup_error"] = str(fixture_error)
                    error = fixture_error
            if vm_setup["write_attempted"]:
                try:
                    write_immersive_setting(base, vm_setup["original"], vm_setup["steps"])
                    vm_setup["restored"] = (read_immersive_setting(base, vm_setup["steps"])
                                            == vm_setup["original"])
                    if not vm_setup["restored"]:
                        raise RuntimeError("VM 몰입 모드 확인 설정의 원래 값을 확인하지 못했습니다.")
                except Exception as restore_error:
                    vm_setup["restored"] = False
                    receipt["status"] = "failed"
                    receipt["restore_error"] = str(restore_error)
                    error = restore_error
            else:
                vm_setup["restored"] = True if vm_setup["snapshot_read"] else None
            receipt["finished_at"] = datetime.now(timezone.utc).isoformat()
            (output / "receipt.json").write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n")
        if error is not None:
            raise RuntimeError(str(error))
        print(f"결과: {receipt['status']} (app UID {report['uid']})\n증거: {output}")
        return 0 if receipt["status"] == "passed" else 1
    except (ValueError, OSError, RuntimeError, subprocess.TimeoutExpired) as error:
        print("오류: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
