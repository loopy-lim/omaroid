package dev.loopy.desktop;

import android.app.ActivityManager;
import android.app.Instrumentation;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

/** Real UI and Android lock-task checks on an explicitly owned VM. */
final class TabletUseTests {
    private final Instrumentation runner;
    final JSONObject evidence = new JSONObject();
    TabletUseTests(Instrumentation runner) { this.runner = runner; }

    void displayScaleAndSoftKeyboardKeepLinuxSession() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            int original = desktop.activity.displayScale();
            try {
                desktop.launch("terminal");
                JSONObject terminal = desktop.waitWindow("loopy-terminal", null, 15000);
                int pid = terminal.getInt("pid");
                runMain(() -> desktop.activity.displayScale(175));
                long until = SystemClock.elapsedRealtime() + 12000;
                JSONObject output = null;
                do {
                    org.json.JSONArray outputs = new org.json.JSONArray(desktop.query("get_outputs"));
                    for (int i=0; i<outputs.length(); i++) if (outputs.getJSONObject(i).optBoolean("active")) output = outputs.getJSONObject(i);
                    if (output != null && Math.abs(output.optDouble("scale") - 1.75) < 0.01) break;
                    SystemClock.sleep(150);
                } while (SystemClock.elapsedRealtime() < until);
                require(output != null && Math.abs(output.optDouble("scale") - 1.75) < 0.01, "saved scale did not reach Sway");
                JSONObject physical = output.getJSONObject("current_mode"), logical = output.getJSONObject("rect");
                require(Math.abs(logical.getInt("width") - physical.getInt("width") / 1.75) <= 2,
                    "desktop logical geometry did not follow scale");
                require(desktop.waitWindow("loopy-terminal", null, 5000).getInt("pid") == pid, "scaling restarted terminal");
                evidence.put("scale_175_actual_output", output);
                touchMenu(desktop); clickOwnText("키보드 표시 / 숨기기");
                await(() -> imeVisible(desktop.activity), "touch menu did not open software keyboard");
                require(desktop.token.equals(desktop.activity.desktopSessionToken()), "IME resize replaced Linux session");
                touchMenu(desktop); clickOwnText("키보드 표시 / 숨기기");
                await(() -> !imeVisible(desktop.activity), "touch menu did not hide software keyboard");
                await(desktop.activity::activeFullSurface, "desktop did not recover after IME");
                require(desktop.waitWindow("loopy-terminal", null, 5000).getInt("pid") == pid, "IME resize restarted terminal");
                evidence.put("touch_ime_show_hide_same_guest", true);
            } finally {
                runMain(() -> {
                    desktop.activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .hideSoftInputFromWindow(desktop.activity.terminalSurface().getWindowToken(), 0);
                    desktop.activity.displayScale(original);
                });
            }
        }
    }
    private static boolean imeVisible(MainActivity activity) {
        android.view.WindowInsets insets = activity.terminalSurface().getRootWindowInsets();
        return insets != null && insets.isVisible(android.view.WindowInsets.Type.ime());
    }

    void emergencyReleaseSurvivesRealRecreation() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            android.app.Application app = (android.app.Application) runner.getTargetContext().getApplicationContext();
            java.util.concurrent.atomic.AtomicReference<MainActivity> replacement = new java.util.concurrent.atomic.AtomicReference<>();
            android.app.Application.ActivityLifecycleCallbacks callbacks = new android.app.Application.ActivityLifecycleCallbacks() {
                public void onActivityCreated(android.app.Activity activity, android.os.Bundle state) {
                    if (activity instanceof MainActivity && activity != desktop.activity && activity.getTaskId() == desktop.activity.getTaskId())
                        replacement.set((MainActivity)activity);
                }
                public void onActivityStarted(android.app.Activity a) { }
                public void onActivityResumed(android.app.Activity a) { }
                public void onActivityPaused(android.app.Activity a) { }
                public void onActivityStopped(android.app.Activity a) { }
                public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle s) { }
                public void onActivityDestroyed(android.app.Activity a) { }
            };
            app.registerActivityLifecycleCallbacks(callbacks);
            try {
                long now = SystemClock.uptimeMillis();
                runner.sendKeySync(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0,
                    KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON));
                runner.sendKeySync(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0));
                await(() -> !desktop.activity.activeFullSurface(), "emergency did not return controls");
                runMain(desktop.activity::recreate);
                await(() -> replacement.get() != null && desktop.token.equals(replacement.get().desktopSessionToken())
                    && replacement.get().hasWindowFocus() && replacement.get().terminalSurface().hostRunning(), "recreated controls did not retain guest");
                MainActivity next = replacement.get();
                require(!next.activeFullSurface(), "recreation silently resumed released input");
                runMain(() -> {
                    require(!next.routeCapturedKey(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_META_LEFT)), "recreated Super still captured");
                    android.view.inputmethod.InputConnection input = next.terminalSurface().onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                    require(!input.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)), "IME fallback bypassed released input");
                });
                java.lang.reflect.Method global = InputPriorityService.class.getDeclaredMethod("globalShortcut", KeyEvent.class);
                global.setAccessible(true);
                require(!(Boolean)global.invoke(new InputPriorityService(), new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_META_LEFT)),
                    "global shortcut still stole released Super");
                runMain(next::openDesktop);
                await(next::activeFullSurface, "explicit resume did not restore input after recreation");
                require(desktop.token.equals(next.desktopSessionToken()), "resume restarted Linux");
                evidence.put("recreated_emergency_controls_keep_guest_and_release_keys", true);
                evidence.put("physical_input", false);
            } finally {
                app.unregisterActivityLifecycleCallbacks(callbacks);
                if (replacement.get() != null) runMain(() -> { replacement.get().stopTerminal(); replacement.get().finish(); });
            }
        }
    }

    void touchMenuAndNarrowControlsKeepLinuxSession() throws Exception {
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            try {
                String token = desktop.token;
                touchMenu(desktop);
                clickOwnText("제어 바 표시");
                await(() -> {
                    final boolean[] shown = {false};
                    runMain(() -> shown[0] = desktop.activity.hasWindowFocus()
                        && findShownButton(desktop.activity.getWindow().getDecorView(), "데스크톱") != null
                        && findShownButton(desktop.activity.getWindow().getDecorView(), "메뉴") != null);
                    return shown[0] && !ownTextPresent("데스크톱 제어");
                }, "touch control did not reveal toolbar after closing its menu");
                ViewGroup content = desktop.activity.findViewById(android.R.id.content);
                View root = content.getChildAt(0);
                int original = root.getLayoutParams().width;
                int narrow = Math.round(360 * desktop.activity.getResources().getDisplayMetrics().density);
                try {
                    runMain(() -> { ViewGroup.LayoutParams params = root.getLayoutParams(); params.width = narrow; root.setLayoutParams(params); });
                    await(() -> root.getWidth() == narrow, "narrow tablet layout did not apply");
                    final int[] buttons = {0};
                    runMain(() -> {
                        Rect outer = new Rect(); root.getGlobalVisibleRect(outer);
                        for (String label : new String[]{"데스크톱", "메뉴"}) {
                            View button = shownButton(desktop.activity.getWindow().getDecorView(), label);
                            Rect actual = new Rect(); require(button.getGlobalVisibleRect(actual), "control is off-screen: " + label);
                            require(outer.contains(actual) && actual.width() == button.getWidth() && actual.height() == button.getHeight(),
                                "narrow layout clips control: " + label);
                            require(actual.height() >= Math.round(44 * desktop.activity.getResources().getDisplayMetrics().density), "touch target too small");
                            buttons[0]++;
                        }
                    });
                    evidence.put("360dp_controls_reachable", buttons[0]);
                } catch (AssertionError failure) {
                    evidence.put("narrow_controls_failure", controlsObservation(desktop.activity)); throw failure;
                } finally {
                    runMain(() -> { ViewGroup.LayoutParams params = root.getLayoutParams(); params.width = original; root.setLayoutParams(params); });
                }
                runMain(desktop.activity::openDesktop);
                await(desktop.activity::activeFullSurface, "desktop did not resume after touch controls");
                require(token.equals(desktop.activity.desktopSessionToken()), "tablet controls restarted Linux");
                evidence.put("touch_controls_same_session", true);
            } catch (AssertionError failure) {
                JSONObject observation = evidence.optJSONObject("narrow_controls_failure");
                if (observation == null) observation = controlsObservation(desktop.activity);
                evidence.put("narrow_controls_failure", observation);
                throw new AssertionError(failure.getMessage() + "; " + observation, failure);
            }
        }
    }

    void linuxFocusBlocksHomeAndEmergencyKeepsGuest() throws Exception {
        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE, "foreign lock task already active");
        int flags = pinWindows(true, 0);
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            boolean requestedPin = false;
            try {
                touchMenu(desktop); clickOwnText("Linux 전용 · 화면 고정"); clickOwnText("시작");
                requestedPin = true;
                approvePin(desktop, "home_emergency");
                require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_PINNED, "ordinary VM entered managed lock mode");
                await(desktop.activity::hasWindowFocus, "pinning did not restore desktop focus");
                GuestCommandErrorTests.verify(runner, desktop, evidence);
                runMain(() -> {
                    AndroidApps catalog = new AndroidApps(desktop.activity, desktop.activity::showOperationError);
                    try { catalog.browser(); } finally { catalog.close(); }
                    require(desktop.activity.linuxFocusActive(), "rejected Android launch silently unpinned Linux");
                    android.view.inputmethod.InputConnection input = desktop.activity.terminalSurface()
                        .onCreateInputConnection(new android.view.inputmethod.EditorInfo());
                    require(!input.commitText("x".repeat(65537), 1), "oversized IME input was accepted");
                    require(desktop.activity.linuxFocusActive(), "IME validation error silently unpinned Linux");
                    desktop.activity.openDesktop();
                });
                await(desktop.activity::activeFullSurface, "desktop did not recover after rejected operation");
                evidence.put("rejected_android_launch_and_ime_keep_pin", true);
                touchMenu(desktop); clickOwnText("설정"); clickOwnText("실사용 준비 · 권한/진단");
                clickOwnText("입력 우선권 설정");
                TabletPermissionDiagnostics.awaitVisibleBlocked(runner, desktop, evidence, "permissions");
                require(desktop.activity.linuxFocusActive(), "permission settings bypassed Linux pin");
                clickOwnText("대체 방법"); clickOwnText("입력기 선택");
                TabletPermissionDiagnostics.awaitVisibleBlocked(runner, desktop, evidence, "alternatives");
                require(desktop.activity.linuxFocusActive(), "IME picker bypassed Linux pin");
                clickOwnText("완료");
                runMain(desktop.activity::openDesktop);
                await(desktop.activity::activeFullSurface, "desktop did not recover after blocked settings");
                evidence.put("permission_and_alternatives_preserve_pin", true);
                systemKey(KeyEvent.KEYCODE_HOME); SystemClock.sleep(500);
                require(desktop.activity.hasWindowFocus() && desktop.activity.linuxFocusActive(), "Home escaped pinned Linux");
                systemKey(KeyEvent.KEYCODE_APP_SWITCH); SystemClock.sleep(500);
                require(desktop.activity.hasWindowFocus() && desktop.activity.linuxFocusActive(), "Recents escaped pinned Linux");
                evidence.put("android_home_and_recents_blocked", true);
                long now = SystemClock.uptimeMillis();
                runner.sendKeySync(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ESCAPE, 0,
                    KeyEvent.META_CTRL_ON | KeyEvent.META_ALT_ON));
                runner.sendKeySync(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ESCAPE, 0));
                await(() -> manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE
                    && !desktop.activity.activeFullSurface(), "emergency did not unpin and return controls");
                require(desktop.token.equals(desktop.activity.desktopSessionToken()) && NativeBridge.diagnostics().startsWith("running:"),
                    "unpinning terminated Linux work");
                evidence.put("screen_pinning_escape_same_guest", true);
                runMain(() -> require(!desktop.activity.routeCapturedKey(new KeyEvent(KeyEvent.ACTION_DOWN,
                    KeyEvent.KEYCODE_META_LEFT)), "released keyboard priority still forwards Super to Linux"));
                evidence.put("emergency_releases_keyboard_priority", true);
            } finally {
                if (requestedPin && !desktop.activity.linuxFocusActive())
                    clickNode("com.android.systemui:id/screen_pinning_cancel_button", true);
                runMain(desktop.activity::openControls);
                runMain(desktop.activity::stopTerminal);
                await(() -> manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE, "test left VM pinned");
            }
        } finally { pinWindows(false, flags); }
    }
    void linuxFocusTouchStopCompletesAfterUnpin() throws Exception {
        ActivityManager manager = runner.getTargetContext().getSystemService(ActivityManager.class);
        require(manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE, "foreign lock task already active");
        int flags = pinWindows(true, 0);
        try (DesktopTestSession desktop = new DesktopTestSession(runner, evidence)) {
            boolean requestedPin = false;
            try {
                touchMenu(desktop); clickOwnText("Linux 전용 · 화면 고정"); clickOwnText("시작");
                requestedPin = true;
                approvePin(desktop, "touch_stop");
                touchMenu(desktop); clickOwnText("세션 종료");
                await(() -> ownTextPresent("Linux 세션 종료"), "touch stop did not open its confirmation"); clickOwnText("세션 종료");
                TabletStopDiagnostics.awaitStopped(runner, desktop, evidence);
                evidence.put("touch_stop_unpins_then_stops_same_request", true);
            } finally {
                if (requestedPin && !desktop.activity.linuxFocusActive())
                    clickNode("com.android.systemui:id/screen_pinning_cancel_button", true);
                runMain(desktop.activity::stopTerminal);
                await(() -> manager.getLockTaskModeState() == ActivityManager.LOCK_TASK_MODE_NONE, "touch-stop test left pin active");
            }
        } finally { pinWindows(false, flags); }
    }

    private void runMain(Runnable action) {
        final Throwable[] failure = {null};
        runner.runOnMainSync(() -> { try { action.run(); } catch (Throwable error) { failure[0] = error; } });
        if (failure[0] instanceof Error) throw (Error)failure[0];
        if (failure[0] instanceof RuntimeException) throw (RuntimeException)failure[0];
        if (failure[0] != null) throw new AssertionError("main-thread test action failed", failure[0]);
    }
    private JSONObject controlsObservation(MainActivity activity) {
        JSONObject result = new JSONObject();
        runMain(() -> {
            try {
                java.lang.reflect.Field field = MainActivity.class.getDeclaredField("chrome"); field.setAccessible(true);
                result.put("focus", activity.hasWindowFocus()).put("fullscreen", ((DesktopChrome)field.get(activity)).fullscreen())
                    .put("pin", activity.linuxFocusStatus()).put("active_full_surface", activity.activeFullSurface());
                org.json.JSONArray nodes = new org.json.JSONArray(); viewNodes(activity.getWindow().getDecorView(), nodes); result.put("views", nodes);
            } catch (Exception failure) { throw new AssertionError("control observation failed", failure); }
        });
        return result;
    }
    private void viewNodes(View view, org.json.JSONArray nodes) throws org.json.JSONException {
        if (nodes.length() >= 40) return;
        String text = view instanceof android.widget.TextView ? String.valueOf(((android.widget.TextView)view).getText()) : "";
        nodes.put(new JSONObject().put("class", view.getClass().getSimpleName()).put("shown", view.isShown())
            .put("visibility", view.getVisibility()).put("text", text.substring(0, Math.min(160, text.length())))
            .put("width", view.getWidth()).put("height", view.getHeight()));
        if (view instanceof ViewGroup) for (int i=0; i<((ViewGroup)view).getChildCount() && nodes.length()<40; i++)
            viewNodes(((ViewGroup)view).getChildAt(i), nodes);
    }

    private int pinWindows(boolean enable, int original) {
        android.accessibilityservice.AccessibilityServiceInfo info = runner.getUiAutomation().getServiceInfo();
        int previous = info.flags;
        info.flags = enable ? previous | android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS : original;
        runner.getUiAutomation().setServiceInfo(info);
        return previous;
    }

    private void approvePin(DesktopTestSession desktop, String purpose) throws Exception {
        JSONObject approval = new JSONObject();
        try { SystemPinApproval.approve(runner, desktop.activity.getTaskId(), approval); }
        catch (AssertionError failure) {
            JSONObject state = new JSONObject()
                .put("activity_status", desktop.activity.terminalStatus())
                .put("focus", desktop.activity.hasWindowFocus())
                .put("fullscreen", desktop.activity.activeFullSurface())
                .put("host_running", desktop.activity.terminalSurface().hostRunning())
                .put("pin_status", desktop.activity.linuxFocusStatus())
                .put("system_enabled", android.provider.Settings.System.getInt(
                    runner.getTargetContext().getContentResolver(), "lock_to_app_enabled", -1))
                .put("keyguard_locked", runner.getTargetContext().getSystemService(android.app.KeyguardManager.class).isKeyguardLocked())
                .put("automation_flags", runner.getUiAutomation().getServiceInfo().flags)
                .put("request", pinRequestState(desktop.activity))
                .put("windows", windowObservation());
            AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow();
            if (root != null) {
                try {
                    state.put("active_package", String.valueOf(root.getPackageName()));
                    org.json.JSONArray nodes = new org.json.JSONArray(); pinNodes(root, nodes); state.put("active_nodes", nodes);
                } finally { root.recycle(); }
            }
            evidence.put("pin_failure_observation", state);
            throw new AssertionError(failure.getMessage() + "; " + state, failure);
        } finally { evidence.put("pin_approval_" + purpose, approval); }
    }
    private JSONObject pinRequestState(MainActivity activity) throws Exception {
        java.lang.reflect.Field owner = MainActivity.class.getDeclaredField("linuxFocus"); owner.setAccessible(true);
        Object focus = owner.get(activity);
        java.lang.reflect.Field pending = LinuxFocus.class.getDeclaredField("pending"), deadline = LinuxFocus.class.getDeclaredField("deadline");
        pending.setAccessible(true); deadline.setAccessible(true);
        return new JSONObject().put("pending", pending.getBoolean(focus)).put("deadline", deadline.getLong(focus))
            .put("now", SystemClock.elapsedRealtime());
    }
    private void pinNodes(AccessibilityNodeInfo node, org.json.JSONArray nodes) throws org.json.JSONException {
        if (nodes.length() >= 40) return;
        String text = String.valueOf(node.getText());
        nodes.put(new JSONObject().put("id", String.valueOf(node.getViewIdResourceName()))
            .put("class", String.valueOf(node.getClassName())).put("text", text.substring(0, Math.min(160, text.length())))
            .put("clickable", node.isClickable()));
        for (int i=0; i<node.getChildCount() && nodes.length()<40; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) { try { pinNodes(child, nodes); } finally { child.recycle(); } }
        }
    }
    private void touchMenu(DesktopTestSession desktop) {
        final Rect bounds = new Rect();
        final int[] location = new int[2], decorLocation = new int[2];
        runMain(() -> {
            View button = shownButton(desktop.activity.getWindow().getDecorView(), "메뉴");
            button.getLocationOnScreen(location); desktop.activity.getWindow().getDecorView().getLocationOnScreen(decorLocation);
            bounds.set(location[0], location[1], location[0] + button.getWidth(), location[1] + button.getHeight());
            require(button.isShown() && !bounds.isEmpty(), "fullscreen touch menu absent");
            try {
                android.graphics.Insets gestures = button.getRootWindowInsets().getInsets(android.view.WindowInsets.Type.mandatorySystemGestures());
                evidence.put("menu_touch_bounds", bounds.toShortString()).put("menu_touch_decor_origin", decorLocation[0] + "," + decorLocation[1])
                    .put("mandatory_gesture_insets", gestures.toString());
                android.graphics.Insets reserved = button.getRootWindowInsets().getInsets(android.view.WindowInsets.Type.systemGestures());
                Rect window = desktop.activity.getWindowManager().getCurrentWindowMetrics().getBounds();
                evidence.put("menu_window_bounds", window.toShortString()).put("system_gesture_insets", reserved.toString());
                require(bounds.left >= window.left + reserved.left && bounds.right <= window.right - reserved.right
                    && bounds.bottom <= window.bottom - reserved.bottom, "fullscreen menu overlaps Android gesture area");
            } catch (org.json.JSONException impossible) { throw new AssertionError(impossible); }
        });
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, bounds.centerX(), bounds.centerY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            try { require(runner.getUiAutomation().injectInputEvent(event, true), "touch menu injection refused"); }
            finally { event.recycle(); }
        }
        try { await(() -> ownTextPresent("데스크톱 제어"), "touch did not open desktop controls"); }
        catch (AssertionError failure) {
            try { org.json.JSONArray windows = windowObservation(); evidence.put("menu_failure_windows", windows);
                throw new AssertionError(failure.getMessage() + "; " + windows, failure);
            } catch (org.json.JSONException diagnosticFailure) { throw failure; }
        }
    }
    private static View shownButton(View root, String text) {
        View button = findShownButton(root, text);
        if (button == null) throw new AssertionError("visible button absent: " + text);
        return button;
    }
    private static View findShownButton(View root, String text) {
        ArrayList<View> found = new ArrayList<>(); root.findViewsWithText(found, text, View.FIND_VIEWS_WITH_TEXT);
        for (View view : found) if (view instanceof Button && text.contentEquals(((Button)view).getText()) && view.isShown()) return view;
        return null;
    }
    private boolean ownTextPresent(String text) {
        AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow(); if (root == null) return false;
        try {
            if (!runner.getTargetContext().getPackageName().equals(String.valueOf(root.getPackageName()))) return false;
            List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
            boolean result = false;
            for (AccessibilityNodeInfo node : nodes) {
                CharSequence actual = node.getText();
                if (node.isVisibleToUser() && actual != null && actual.toString().contains(text)) result = true;
                node.recycle();
            }
            return result;
        } finally { root.recycle(); }
    }
    private void clickOwnText(String text) {
        try { await(() -> clickNode(text, false), "own control absent: " + text); }
        catch (AssertionError failure) {
            try {
                org.json.JSONArray windows = windowObservation(); evidence.put("control_failure_windows", windows);
                throw new AssertionError(failure.getMessage() + "; " + windows, failure);
            } catch (org.json.JSONException diagnosticFailure) { throw failure; }
        }
    }
    private boolean clickNode(String name, boolean system) { return clickNode(name, system, true); }
    private boolean clickNode(String name, boolean system, boolean click) {
        if (system) {
            List<android.view.accessibility.AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
            try {
                for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) { try { if (clickRoot(root, name, true, click)) return true; } finally { root.recycle(); } }
                }
                return false;
            } finally { for (android.view.accessibility.AccessibilityWindowInfo window : windows) window.recycle(); }
        }
        AccessibilityNodeInfo root = runner.getUiAutomation().getRootInActiveWindow(); if (root == null) return false;
        try { return clickRoot(root, name, false, click); } finally { root.recycle(); }
    }
    private boolean clickRoot(AccessibilityNodeInfo root, String name, boolean system, boolean click) {
            String expected = system ? "com.android.systemui" : runner.getTargetContext().getPackageName();
            if (!expected.equals(String.valueOf(root.getPackageName()))) return false;
            List<AccessibilityNodeInfo> nodes;
            if (system) {
                nodes = new ArrayList<>(); findSystemId(root, name, nodes, new int[]{0});
            } else nodes = root.findAccessibilityNodeInfosByText(name);
            try {
                for (AccessibilityNodeInfo node : nodes) {
                    if (!system && !name.equals(String.valueOf(node.getText()))) continue;
                    if (!click) return true;
                    if (!node.isVisibleToUser()) { node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId()); continue; }
                    Rect bounds = new Rect(); node.getBoundsInScreen(bounds);
                    if (bounds.isEmpty()) continue;
                    long now = SystemClock.uptimeMillis();
                    boolean accepted = true;
                    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                        MotionEvent event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, bounds.centerX(), bounds.centerY(), 0);
                        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                        try { accepted &= runner.getUiAutomation().injectInputEvent(event, true); }
                        finally { event.recycle(); }
                    }
                    if (accepted) return true;
                }
                return false;
            } finally { for (AccessibilityNodeInfo node : nodes) node.recycle(); }
    }
    private void findSystemId(AccessibilityNodeInfo node, String id, List<AccessibilityNodeInfo> found, int[] visited) {
        if (visited[0]++ >= 120) return;
        if (id.equals(node.getViewIdResourceName())) found.add(AccessibilityNodeInfo.obtain(node));
        for (int i=0; i<node.getChildCount() && visited[0]<120; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) { try { findSystemId(child, id, found, visited); } finally { child.recycle(); } }
        }
    }
    private org.json.JSONArray windowObservation() throws org.json.JSONException {
        org.json.JSONArray result = new org.json.JSONArray();
        List<android.view.accessibility.AccessibilityWindowInfo> windows = runner.getUiAutomation().getWindows();
        try {
            for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                if (result.length() >= 16) break;
                JSONObject value = new JSONObject().put("title", String.valueOf(window.getTitle()))
                    .put("type", window.getType()).put("focused", window.isFocused()).put("active", window.isActive());
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null) {
                    try {
                        value.put("package", String.valueOf(root.getPackageName()));
                        value.put("pin_confirm", clickRoot(root, "com.android.systemui:id/screen_pinning_ok_button", true, false));
                        value.put("pin_cancel", clickRoot(root, "com.android.systemui:id/screen_pinning_cancel_button", true, false));
                        if ("com.android.systemui".equals(String.valueOf(root.getPackageName()))
                            || runner.getTargetContext().getPackageName().equals(String.valueOf(root.getPackageName()))) {
                            org.json.JSONArray nodes = new org.json.JSONArray(); pinNodes(root, nodes); value.put("nodes", nodes);
                        }
                    } finally { root.recycle(); }
                }
                result.put(value);
            }
        } finally { for (android.view.accessibility.AccessibilityWindowInfo window : windows) window.recycle(); }
        return result;
    }
    private void systemKey(int code) {
        long now = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            KeyEvent event = new KeyEvent(now, SystemClock.uptimeMillis(), action, code, 0);
            require(runner.getUiAutomation().injectInputEvent(event, true), "system key injection refused");
        }
    }
    private static void await(Check check, String message) {
        long deadline = SystemClock.elapsedRealtime() + 12000;
        do { if (check.ready()) return; SystemClock.sleep(100); } while (SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError(message);
    }
    private interface Check { boolean ready(); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
