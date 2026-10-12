package dev.loopy.desktop;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;

/** Tests run inside the application process and produce a machine-readable receipt. */
public final class TestRunner extends Instrumentation {
    private boolean desktopOnly;
    private boolean nativeOnly;
    private String requestedCase;
    private Bundle testArguments;
    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        testArguments = arguments == null ? new Bundle() : new Bundle(arguments);
        requestedCase = arguments == null ? null : arguments.getString("case");
        nativeOnly = arguments != null && "termux".equals(arguments.getString("suite"));
        desktopOnly = !nativeOnly && (arguments == null || !"terminal".equals(arguments.getString("suite")));
        start();
    }

    @Override public void onStart() {
        JSONObject report = new JSONObject();
        JSONArray tests = new JSONArray();
        int failures = 0;
        RuntimeTests suite = new RuntimeTests(getTargetContext());
        String[] names = {"executesRealLinux", "supportsGuestWorkingDirectory", "preservesNonzeroExit", "timesOutAndCanRunAgain", "boundsOutputWithoutBlocking"};
        if (!desktopOnly && !nativeOnly) failures += runSuite(suite, names, tests);
        String[] waylandNames = {"displaysRealLinuxTerminal", "keyboardReachesGuest", "clipboardReachesLinuxAndAndroid", "stopsAndReopensSurface",
            "scrollChangesDisplayedTerminalPixels", "surfaceDestructionAndCreationRetainsTerminal", "repeatedLaunchRestoresKeyboardFocus"};
        WaylandTests wayland = new WaylandTests(this);
        if (!desktopOnly && !nativeOnly) failures += runSuite(wayland, waylandNames, tests);
        ProcessTests processes = new ProcessTests(getTargetContext());
        if (!desktopOnly && !nativeOnly) failures += runSuite(processes, new String[]{"closeReapsDetachedGuestAndPreservesOtherSession", "noGuestProcessesRemainAfterUiTests"}, tests);
        RemoteConnectionTests remote = new RemoteConnectionTests(this, testArguments);
        if (desktopOnly) failures += runSuite(remote, new String[]{"remoteMenuOpensNativeWaylandConnectionWindow",
            "sshClientExchangesAuthenticatedLoopbackWitness", "remoteVncDisplaysPixelsAndReturnsNativeInput"}, tests);
        PortableShellTests portableShell = new PortableShellTests(this);
        if (desktopOnly) failures += runSuite(portableShell, new String[]{"portableShellStartsWithNativePreparedCache",
            "desktopTerminalAcceptsInputAfterStartup"}, tests);
        DesktopTests desktop = new DesktopTests(this);
        if (desktopOnly) failures += runSuite(desktop, new String[]{"desktopPackagesAvailable", "displaysRealWaylandDesktop", "desktopKeyboardCreatesTiledWindows",
            "desktopKeyboardSwitchesWorkspaces", "desktopLauncherStartsEditor", "desktopResizesWithoutRestartingApps", "desktopRapidSwitchKeepsNewSessionIpc",
            "desktopStopsWithoutGuestProcesses"}, tests);
        if (desktopOnly) failures += runSuite(new InputPriorityTests(getTargetContext()), new String[]{"serviceDeclaresPreDispatchKeyCapability",
            "capturedChordRemainsBalancedAcrossFocusLoss", "unhandledAndOtherDeviceKeysPassThrough"}, tests);
        DesktopProductTests product = new DesktopProductTests(this);
        if (desktopOnly) failures += runSuite(product, new String[]{"keepsGuestAcrossActivityRecreation", "desktopClipboardRoundTrip", "desktopUnicodeInput"}, tests);
        DesktopApplicationTests applications = new DesktopApplicationTests(this);
        DesktopPointerTests pointers = new DesktopPointerTests(this);
        if (desktopOnly) failures += runSuite(applications, new String[]{"linuxBrowserLoadsAndEditsWebPage", "guiCodeEditorSavesSharedFile", "linuxBrowserOpensHttpsSite"}, tests);
        if (desktopOnly) failures += runSuite(pointers, new String[]{"genericTouchpadTapNavigatesLinuxGui", "capturedTouchpadScrollsLinuxBrowser",
            "batchedCapturedMouseMovesLinuxPointer"}, tests);
        DailyUseTests dailyUse = new DailyUseTests(this);
        if (desktopOnly) failures += runSuite(dailyUse, new String[]{"gpuComposesDesktopAndSurvivesSurfaceReplacement",
            "emergencyChordReturnsControlsWithoutStoppingLinux", "permissionPanelReopensFromSettingsAndKeepsSession",
            "homeRoleCandidateIsRegistered", "guestExitShowsExplicitRecovery"}, tests);
        LifecycleTests lifecycle = new LifecycleTests(this);
        if (desktopOnly) failures += runSuite(lifecycle, new String[]{"displayFailureReturnsControlsAndPreservesLinux",
            "queuedRecoveryRestoresFullscreen", "failedOmarchyPreparationKeepsCurrentDesktop"}, tests);
        AutoDockTests automaticInput = new AutoDockTests(this);
        if (desktopOnly) failures += runSuite(automaticInput, new String[]{"emergencyExitSurvivesAutomaticDeviceRefresh"}, tests);
        GraphicsTests graphics = new GraphicsTests(this, "1".equals(testArguments.getString("virgl_gdk_es")));
        if (desktopOnly) failures += runSuite(graphics, new String[]{"guestGraphicsSelectsVerifiedSoftware",
            "guestOpenGlPixelsReachDesktop", "graphicsDiagnosticsRejectForeignIdentity", "virglServerProbeAndShutdown", "guestVirglWindowUsesVerifiedProxyOrFallback",
            "guestGlFailureShowsCairoFallback"}, tests);
        WaylandEntryTests waylandEntry = new WaylandEntryTests(this);
        if (desktopOnly) failures += runSuite(waylandEntry, new String[]{"launcherStartsNativeWaylandDesktop",
            "focusedKeyboardWritesExactWaylandCommand"}, tests);
        TabletUseTests tablet = new TabletUseTests(this);
        if (desktopOnly) failures += runSuite(tablet, new String[]{"touchMenuAndNarrowControlsKeepLinuxSession",
            "linuxFocusBlocksHomeAndEmergencyKeepsGuest", "linuxFocusTouchStopCompletesAfterUnpin", "displayScaleAndSoftKeyboardKeepLinuxSession", "emergencyReleaseSurvivesRealRecreation"}, tests);
        TabletInputTests tabletInput = new TabletInputTests(this);
        if (desktopOnly) failures += runSuite(tabletInput, new String[]{"imeCompositionDeletionAndLargePasteStayOrdered",
            "touchscreenClickScrollAndRightTapReachLinuxBrowser"}, tests);
        SharedFilesTests sharedFiles = new SharedFilesTests(this);
        if (desktopOnly) failures += runSuite(sharedFiles, new String[]{"sharedFilesRoundTripThroughContentResolver",
            "sharedFilesRejectsInvalidDocumentRoutes"}, tests);
        AndroidAppTaskTests androidApps = new AndroidAppTaskTests(this);
        if (desktopOnly) failures += runSuite(androidApps, new String[]{"androidCatalogLaunchKeepsDesktopTaskIndependent"}, tests);
        NativeTermuxTests nativeTermux = new NativeTermuxTests(this);
        if (nativeOnly) failures += runSuite(nativeTermux, new String[]{"nativeCommandStartsRealX11AndWindowManager",
            "nativeKeyboardCreatesWindowAndWritesFile", "nativeUnicodeClipboardReachesTerminal", "nativeMouseFocusesTiledWindowAndScrolls", "nativeInputPresetRestoresAndReopensThroughControls", "nativeStopReapsOwnedSession"}, tests);
        try {
            report.put("uid", android.os.Process.myUid());
            report.put("selinux_context", readContext());
            report.put("target_sdk", getTargetContext().getApplicationInfo().targetSdkVersion);
            report.put("sdk", android.os.Build.VERSION.SDK_INT);
            report.put("tests", tests);
            report.put("runtime_evidence", suite.evidence);
            report.put("portable_shell_evidence", portableShell.evidence);
            report.put("wayland_evidence", wayland.evidence);
            report.put("process_evidence", processes.evidence);
            report.put("desktop_evidence", desktop.evidence);
            report.put("product_evidence", product.evidence);
            report.put("application_evidence", applications.evidence);
            report.put("pointer_evidence", pointers.evidence);
            report.put("daily_use_evidence", dailyUse.evidence);
            report.put("lifecycle_evidence", lifecycle.evidence);
            report.put("automatic_input_evidence", automaticInput.evidence);
            report.put("graphics_evidence", graphics.evidence);
            report.put("wayland_entry_evidence", waylandEntry.evidence);
            report.put("remote_connection_evidence", remote.evidence);
            report.put("tablet_evidence", tablet.evidence);
            report.put("tablet_input_evidence", tabletInput.evidence);
            report.put("shared_files_evidence", sharedFiles.evidence);
            report.put("android_app_task_evidence", androidApps.evidence);
            report.put("native_termux_evidence", nativeTermux.evidence);
            report.put("failures", failures);
        } catch (Exception ignored) { }
        Bundle results = new Bundle();
        results.putString("report", report.toString());
        results.putString("stream", "\nLoopy runtime tests: " + (tests.length() - failures) + "/" + tests.length() + " passed\n");
        finish(failures == 0 ? Activity.RESULT_OK : Activity.RESULT_CANCELED, results);
    }

    private int runSuite(Object suite, String[] names, JSONArray tests) {
        int failures = 0;
        for (String name : names) {
            if (requestedCase != null && !requestedCase.equals(name)) continue;
            JSONObject item = new JSONObject();
            Log.i("LoopyTests", name + " started");
            try {
                item.put("name", name);
                long start = android.os.SystemClock.elapsedRealtime();
                if (requestedCase != null && suite instanceof DesktopTests
                    && !"desktopPackagesAvailable".equals(name) && !"displaysRealWaylandDesktop".equals(name)) {
                    DesktopTests desktop = (DesktopTests) suite;
                    desktop.displaysRealWaylandDesktop();
                    desktop.evidence.put("standalone_display_prerequisite", true);
                }
                suite.getClass().getDeclaredMethod(name).invoke(suite);
                item.put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - start);
                item.put("passed", true);
                Log.i("LoopyTests", name + " passed");
            } catch (Throwable failure) {
                failures++;
                Throwable cause = failure.getCause() == null ? failure : failure.getCause();
                Log.i("LoopyTests", name + " error: " + cause);
                try {
                    item.put("passed", false);
                    item.put("error", cause.toString());
                } catch (Exception ignored) { }
            }
            tests.put(item);
        }
        return failures;
    }

    private static String readContext() {
        try {
            byte[] bytes = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/proc/self/attr/current"));
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Exception error) { return "unavailable: " + error.getClass().getSimpleName(); }
    }
}
