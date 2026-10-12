package dev.loopy.desktop;

import android.os.IBinder;
import android.os.Bundle;
import android.os.Process;
import android.util.Pair;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import dev.loopy.desktop.AndroidInsideProtocol.Geometry;

/** Shell SF metadata plus a capability-scoped app WindowSession query. No accessibility registration. */
final class AndroidInsideFocus implements AutoCloseable {
    interface WindowFocus { boolean focused(IBinder windowToken) throws Exception; }
    static final class Scope {
        final int display, task, uid, width, height;
        final long epoch;
        Scope(int display, int task, int uid, long epoch, int width, int height) {
            this.display = display; this.task = task; this.uid = uid; this.epoch = epoch;
            this.width = width; this.height = height;
        }
        boolean same(Scope other) {
            return other != null && display == other.display && task == other.task && uid == other.uid
                && epoch == other.epoch && width == other.width && height == other.height;
        }
    }
    static final class Sample {
        final Object token;
        final int uid, pid, type;
        final boolean visible, focusable, focused;
        Sample(Object token, int uid, int pid, int type, boolean visible, boolean focusable, boolean focused) {
            this.token = token; this.uid = uid; this.pid = pid; this.type = type;
            this.visible = visible; this.focusable = focusable; this.focused = focused;
        }
        boolean sameMetadata(Sample other) {
            return other != null && Objects.equals(token, other.token) && uid == other.uid && pid == other.pid
                && type == other.type && visible == other.visible && focusable == other.focusable;
        }
    }
    static final class Snapshot {
        final Scope scope;
        final long version;
        final int width, height;
        final Sample[] rows;
        Snapshot(Scope scope, long version, int width, int height, Sample... rows) {
            this.scope = scope; this.version = version; this.width = width; this.height = height;
            this.rows = rows == null ? null : rows.clone();
        }
        Snapshot bind(Scope current) { return new Snapshot(current, version, width, height, rows); }
        boolean sameMetadata(Snapshot other) {
            if (other == null || width != other.width || height != other.height || rows.length != other.rows.length)
                return false;
            for (int at = 0; at < rows.length; at++) if (!rows[at].sameMetadata(other.rows[at])) return false;
            return true;
        }
    }
    private static void validate(Scope scope, Snapshot value) throws Exception {
        check(scope != null && scope.display > 0 && scope.task > 0 && scope.uid > 0 && scope.uid != 2000
            && scope.epoch > 0 && scope.width > 0 && scope.height > 0, "inside-focus-scope");
        check(value != null && scope.same(value.scope) && value.version > 0 && value.width == scope.width
            && value.height == scope.height, "inside-focus-scope");
        check(value.rows != null && value.rows.length <= 64, "inside-focus-shape");
        HashSet<Object> tokens = new HashSet<>();
        for (Sample row : value.rows) {
            check(row != null && row.token != null, "inside-focus-window-token");
            check(row.pid > 0, "inside-focus-window-owner");
            check(row.uid == scope.uid, "inside-focus-foreign-window");
            check(row.type >= 1 && row.type < 2000, "inside-focus-window-type");
            check(row.visible && row.focusable, "inside-focus-window-flags");
            check(tokens.add(row.token), "inside-focus-ambiguous");
        }
    }
    static boolean decide(Scope scope, Snapshot queried, Snapshot current) throws Exception {
        validate(scope, queried); validate(scope, current);
        if (queried.version != current.version || !queried.sameMetadata(current)) return false;
        int count = 0;
        for (Sample row : queried.rows) if (row.focused) check(++count == 1, "inside-focus-ambiguous");
        return count == 1;
    }
    private static final class Watch {
        final Scope scope;
        Snapshot snapshot;
        String failure;
        long version;
        Watch(Scope scope) { this.scope = scope; }
    }
    private final Map<Integer, Watch> watches = new HashMap<>();
    private final Listener listener;
    private final int notVisible, notFocusable, noInput, disableUserActivity;
    private final int windowIdTransaction, windowFocusTransaction;
    private boolean unavailable;
    static boolean transactionCodesValid(int windowId, int focused) { return windowId == 24 && focused == 3; }
    private static int transaction(String type, String name) throws Exception {
        java.lang.reflect.Field value = Class.forName(type + "$Stub").getDeclaredField("TRANSACTION_" + name);
        value.setAccessible(true); return value.getInt(null);
    }
    void addTransactionCodes(Bundle request) {
        request.putInt("window_id_transaction", windowIdTransaction);
        request.putInt("window_focus_transaction", windowFocusTransaction);
    }
    AndroidInsideFocus() throws Exception {
        check(Process.myUid() == 2000, "inside-focus-shell");
        windowIdTransaction = transaction("android.view.IWindowSession", "getWindowId");
        windowFocusTransaction = transaction("android.view.IWindowId", "isFocused");
        check(transactionCodesValid(windowIdTransaction, windowFocusTransaction), "inside-focus-api");
        Class<?> config = Class.forName("android.os.InputConfig");
        notVisible = config.getField("NOT_VISIBLE").getInt(null);
        notFocusable = config.getField("NOT_FOCUSABLE").getInt(null);
        noInput = config.getField("NO_INPUT_CHANNEL").getInt(null);
        disableUserActivity = config.getField("DISABLE_USER_ACTIVITY").getInt(null);
        check(notVisible == 2 && notFocusable == 4 && noInput == 1 && disableUserActivity == 2048,
            "inside-focus-api");
        listener = new Listener();
        Pair<InputWindowHandle[], WindowInfosListener.DisplayInfo[]> initial = listener.register();
        if (initial == null || initial.first == null || initial.second == null) {
            listener.unregister(); throw new AndroidInsideDisplay.FixedFailure("inside-focus-shape");
        }
        // No VD is registered yet, so the initial global array is neither read nor retained.
    }
    synchronized void watch(int display, int uid, Geometry geometry) throws Exception {
        check(!unavailable && display > 0 && uid > 0 && uid != 2000, "inside-focus-scope");
        Watch existing = watches.get(display);
        Scope next = new Scope(display, 0, uid, geometry.epoch, geometry.width, geometry.height);
        if (existing != null && existing.scope.same(next)) return;
        check(existing == null || existing.scope.uid == uid && geometry.epoch == existing.scope.epoch + 1,
            "inside-focus-scope");
        check(existing != null || watches.size() < 8, "inside-focus-shape");
        watches.put(display, new Watch(next));
    }
    synchronized void forget(int display) { watches.remove(display); }
    private final class Listener extends WindowInfosListener {
        @Override public void onWindowInfosChanged(InputWindowHandle[] windows, DisplayInfo[] displays) {
            synchronized (AndroidInsideFocus.this) {
                if (unavailable) return;
                for (Watch watch : watches.values()) {
                    try { record(watch, windows, displays); }
                    catch (AndroidInsideDisplay.FixedFailure failure) { watch.failure = failure.code; watch.snapshot = null; }
                    catch (Exception failure) { watch.failure = "inside-focus-shape"; watch.snapshot = null; }
                }
            }
        }
    }
    private void record(Watch watch, InputWindowHandle[] windows, WindowInfosListener.DisplayInfo[] displays)
            throws Exception {
        check(windows != null && displays != null && windows.length <= 4096 && displays.length <= 64,
            "inside-focus-shape");
        int width = 0, height = 0;
        for (WindowInfosListener.DisplayInfo row : displays) {
            check(row != null, "inside-focus-shape");
            if (row.mDisplayId != watch.scope.display) continue;
            check(width == 0 && row.mLogicalSize != null, "inside-focus-shape");
            width = row.mLogicalSize.getWidth(); height = row.mLogicalSize.getHeight();
        }
        ArrayList<Sample> own = new ArrayList<>();
        HashSet<Object> tokens = new HashSet<>();
        for (InputWindowHandle row : windows) {
            check(row != null, "inside-focus-shape");
            // This is the only field inspected on unrelated displays. Names/content are never read.
            if (row.displayId != watch.scope.display) continue;
            boolean visible = (row.inputConfig & notVisible) == 0;
            boolean focusable = (row.inputConfig & (notFocusable | noInput)) == 0;
            if (!visible || !focusable) continue;
            check(row.ownerUid == watch.scope.uid, "inside-focus-foreign-window");
            Object token = row.getWindowToken();
            check(token != null, "inside-focus-window-token");
            check(row.ownerPid > 0, "inside-focus-window-owner");
            check(tokens.size() < 64, "inside-focus-shape");
            check(tokens.add(token), "inside-focus-ambiguous");
            // AInputReceiver's exact type/config pair is an owned input surface, not an IWindow
            // focus witness. It never replaces the ordinary window's authenticated focus query.
            if (row.layoutParamsType == 0 && row.inputConfig == disableUserActivity) continue;
            own.add(new Sample(token, row.ownerUid, row.ownerPid, row.layoutParamsType,
                visible, focusable, false));
        }
        Snapshot next = new Snapshot(watch.scope, watch.version + 1, width, height, own.toArray(new Sample[0]));
        if (watch.snapshot != null && watch.snapshot.sameMetadata(next)) return;
        watch.version++; watch.snapshot = next; watch.failure = null;
    }
    boolean focused(int display, int task, int uid, Geometry geometry, WindowFocus relay) throws Exception {
        Scope scope = new Scope(display, task, uid, geometry.epoch, geometry.width, geometry.height);
        Snapshot before;
        synchronized (this) {
            check(!unavailable, "inside-focus-lifecycle");
            Watch watch = watches.get(display);
            check(watch != null && watch.scope.uid == uid && watch.scope.epoch == geometry.epoch
                && watch.scope.width == geometry.width && watch.scope.height == geometry.height,
                "inside-focus-scope");
            if (watch.failure != null) throw new AndroidInsideDisplay.FixedFailure(watch.failure);
            if (watch.snapshot == null || watch.snapshot.width != geometry.width
                    || watch.snapshot.height != geometry.height) return false;
            before = watch.snapshot.bind(scope);
        }
        validate(scope, before);
        Sample[] queried = new Sample[before.rows.length];
        for (int at = 0; at < queried.length; at++) {
            Sample row = before.rows[at];
            check(row.token instanceof IBinder, "inside-focus-shape");
            queried[at] = new Sample(row.token, row.uid, row.pid, row.type, row.visible, row.focusable,
                relay.focused((IBinder) row.token));
        }
        synchronized (this) {
            Watch watch = watches.get(display);
            check(!unavailable && watch != null && watch.scope.uid == uid
                && watch.scope.epoch == geometry.epoch, "inside-focus-scope");
            if (watch.failure != null) throw new AndroidInsideDisplay.FixedFailure(watch.failure);
            if (watch.snapshot == null || watch.snapshot.width != geometry.width
                    || watch.snapshot.height != geometry.height) return false;
            return decide(scope, new Snapshot(scope, before.version, before.width, before.height, queried),
                watch.snapshot.bind(scope));
        }
    }
    String timeoutCode(int display, int task) { return "inside-focus-timeout"; }
    @Override public void close() {
        synchronized (this) { if (unavailable) return; unavailable = true; watches.clear(); }
        listener.unregister();
    }
    private static void check(boolean value, String code) throws Exception { AndroidInsideDisplay.check(value, code); }
}
