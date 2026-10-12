"""Android's -w output hides custom bundles unless raw result output is requested."""
import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class InstrumentationReportTests(unittest.TestCase):
    def test_app_context_receipt_survives_instrumentation_stream_mode(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            adb = root / "adb"
            setting = root / "immersive-setting.txt"
            setting.write_text("null")
            desktop_names = (
                "desktopPackagesAvailable", "displaysRealWaylandDesktop",
                "desktopKeyboardCreatesTiledWindows", "desktopKeyboardSwitchesWorkspaces",
                "desktopLauncherStartsEditor", "desktopResizesWithoutRestartingApps",
                "desktopRapidSwitchKeepsNewSessionIpc", "desktopStopsWithoutGuestProcesses",
                "serviceDeclaresPreDispatchKeyCapability", "capturedChordRemainsBalancedAcrossFocusLoss",
                "unhandledAndOtherDeviceKeysPassThrough", "keepsGuestAcrossActivityRecreation",
                "desktopClipboardRoundTrip", "desktopUnicodeInput",
                "linuxBrowserLoadsAndEditsWebPage", "guiCodeEditorSavesSharedFile",
                "linuxBrowserOpensHttpsSite",
                "genericTouchpadTapNavigatesLinuxGui", "capturedTouchpadScrollsLinuxBrowser",
                "batchedCapturedMouseMovesLinuxPointer",
                "gpuComposesDesktopAndSurvivesSurfaceReplacement", "emergencyChordReturnsControlsWithoutStoppingLinux",
                "permissionPanelReopensFromSettingsAndKeepsSession",
                "homeRoleCandidateIsRegistered", "guestExitShowsExplicitRecovery",
                "displayFailureReturnsControlsAndPreservesLinux", "queuedRecoveryRestoresFullscreen",
                "emergencyExitSurvivesAutomaticDeviceRefresh",
                "guestGraphicsSelectsVerifiedSoftware", "guestOpenGlPixelsReachDesktop",
                "graphicsDiagnosticsRejectForeignIdentity",
                "virglServerProbeAndShutdown", "guestVirglWindowUsesVerifiedProxyOrFallback",
                "guestGlFailureShowsCairoFallback",
                "launcherStartsNativeWaylandDesktop", "focusedKeyboardWritesExactWaylandCommand",
                "touchMenuAndNarrowControlsKeepLinuxSession", "linuxFocusBlocksHomeAndEmergencyKeepsGuest", "linuxFocusTouchStopCompletesAfterUnpin",
                "remoteMenuOpensNativeWaylandConnectionWindow", "sshClientExchangesAuthenticatedLoopbackWitness",
                "displayScaleAndSoftKeyboardKeepLinuxSession", "emergencyReleaseSurvivesRealRecreation", "imeCompositionDeletionAndLargePasteStayOrdered",
                "touchscreenClickScrollAndRightTapReachLinuxBrowser", "sharedFilesRoundTripThroughContentResolver",
                "sharedFilesRejectsInvalidDocumentRoutes", "androidCatalogLaunchKeepsDesktopTaskIndependent", "remoteVncDisplaysPixelsAndReturnsNativeInput",
            )
            report = {"uid": 10123, "failures": 0,
                      "tests": [{"name": name, "passed": True} for name in desktop_names]}
            adb.write_text(
                "#!/usr/bin/env python3\nimport shlex,sys\n"
                "from pathlib import Path\n"
                "a=sys.argv[1:]\n"
                "remote=a[a.index('shell')+1:] if 'shell' in a else []\n"
                "remote=shlex.split(remote[0]) if len(remote)==1 else remote\n"
                f"setting=Path({str(setting)!r})\n"
                "if remote[:1]==['settings'] and remote[2]=='system': setting=setting.with_name('pin-setting.txt'); setting.write_text('null') if not setting.exists() else None\n"
            "if remote[:2]==['settings','get']: print(setting.read_text())\n"
                "elif remote[:2]==['settings','put']: setting.write_text(remote[-1])\n"
                "elif remote[:2]==['settings','delete']: setting.write_text('null')\n"
                "elif 'get-state' in a: print('device')\n"
                "elif 'getprop' in a: print('1')\n"
                "elif 'install' in a: print('Success')\n"
                "elif 'instrument' in remote:\n"
                f" print('INSTRUMENTATION_RESULT: report='+{json.dumps(report)!r} if '-r' in remote else 'Loopy runtime tests: 14/14 passed')\n"
            )
            adb.chmod(0o755)
            endpoint = root / "endpoint.json"
            endpoint.write_text(json.dumps({"host": "127.0.0.1", "user": "loopy-fixture", "port": 32123,
                                            "nonce": "a" * 32, "public_key": "ssh-rsa " + "A" * 256}))
            output = root / "receipt"
            result = subprocess.run([sys.executable, str(ROOT / "tools/test_android_vm.py"),
                                     "--adb", str(adb), "--serial", "emulator-5580", "--output", str(output),
                                     "--ssh-fixture-endpoint", str(endpoint)],
                                    capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stderr)
            receipt = json.loads((output / "receipt.json").read_text())
            self.assertEqual(receipt["app_report"]["uid"], 10123)
            self.assertEqual(receipt["status"], "passed")
            self.assertTrue(receipt["vm_setup"]["restored"])
            self.assertEqual(setting.read_text(), "null")


if __name__ == "__main__":
    unittest.main()
