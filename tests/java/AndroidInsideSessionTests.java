package dev.loopy.desktop;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import static dev.loopy.desktop.AndroidInsideProtocol.*;

/** Source-only behavioral harness; execute with an ordinary JDK, without Android fixtures. */
public final class AndroidInsideSessionTests {
    private static final Target TARGET = new Target("org.example/.Main", 10123);
    private static final String TOKEN = "session-123", WINDOW = "0123456789abcdef0123456789abcdef";
    private static final Geometry G = new Geometry(1, 640, 480, 160);
    private static int cases;

    public static void main(String[] args) throws Exception {
        unavailableAndAttach();
        focusedBalancedInput();
        resizeFence();
        frameBackpressure();
        borrowedFrameRetirement();
        connectionAndClose();
        deadlinesAndBounds();
        controlCodec();
        System.out.println("PASS inside session: " + cases + " assertions");
    }

    private static BackendIdentity peer(long generation) {
        return new BackendIdentity(2000, 1234, 999, generation, REQUIRED_CAPABILITIES,
            new HashSet<>(Arrays.asList(1, 30, 88)));
    }
    private static AndroidInsideSession session() { return new AndroidInsideSession(TOKEN, WINDOW, TARGET, G); }
    private static TaskLease lease(Command open, int task, int display) {
        return new TaskLease(open.stamp, TARGET, task, display);
    }
    private static TaskObservation seen(TaskLease lease, boolean focused) {
        return new TaskObservation(lease, TARGET.uid, true, true, focused);
    }
    private static AndroidInsideSession attached() {
        AndroidInsideSession s = session(); Command open = s.open(peer(1), 10);
        check(s.attached(lease(open, 42, 7), G, 11), "exact attach rejected");
        return s;
    }
    private static void unavailableAndAttach() {
        AndroidInsideSession s = session();
        check(s.status() == AndroidInsideSession.Status.HOST_UNAVAILABLE, "missing host must be explicit");
        check(s.key(null, 30, true) == null, "unavailable backend emitted input");
        Command open = s.open(peer(1), 10);
        check(open.action == Action.OPEN && open.target.same(TARGET), "open lost catalog target");
        TaskLease wrong = new TaskLease(open.stamp, new Target("org.other/.Main", 10124), 42, 7);
        check(!s.attached(wrong, G, 11), "foreign catalog target attached");
        check(!s.attached(lease(open, 42, 7), new Geometry(1, 641, 480, 160), 11), "wrong attach extent");
        check(s.attached(lease(open, 42, 7), G, 11), "valid attach unavailable");
        check(!s.attached(lease(open, 43, 7), G, 12), "second task replaced the lease");
    }
    private static void focusedBalancedInput() {
        AndroidInsideSession s = attached(); TaskLease t = s.task();
        check(s.key(seen(t, true), 30, true) == null, "key before Wayland focus ACK");
        Command focus = s.focus(true, seen(t, false)).get(0);
        check(focus.action == Action.FOCUS, "missing focus request");
        check(s.focused(seen(t, true), focus.sequence), "focused exact task not admitted");
        check(s.pointer(seen(t, true), 100, 80) != null, "valid pointer lost");
        check(s.pointer(seen(t, true), 640, 80) == null, "out-of-bounds pointer admitted");
        check(s.button(seen(t, true), 1, true) != null, "button down lost");
        check(s.button(seen(t, true), 1, true) == null, "duplicate down emitted");
        check(s.button(seen(t, true), 2, false) == null, "unpaired release emitted");
        check(s.key(seen(t, true), 30, true) != null, "mapped key down lost");
        check(s.repeat(seen(t, true), 30).action == Action.KEY_REPEAT, "held key repeat lost");
        check(s.repeat(seen(t, true), 88) == null, "unheld key repeated");
        check(s.key(seen(t, true), 31, true) == null, "unadmitted key forwarded");
        List<Command> lost = s.focus(false, seen(t, true));
        check(lost.size() == 2 && lost.get(0).action == Action.RELEASE_ALL, "focus loss did not release first");
        check(s.key(seen(t, true), 30, false) == null, "old key up replayed after focus loss");
        check(s.needsInputRetirement() && s.focus(true, seen(t, false)).isEmpty(), "unacknowledged release re-enabled input");
        check(!s.releasedInputs(seen(t, true), lost.get(1).sequence), "wrong release ACK accepted");
        check(s.releasedInputs(seen(t, true), lost.get(0).sequence), "exact release ACK lost");
        TaskObservation foreign = new TaskObservation(new TaskLease(t.stamp, TARGET, 99, 7), TARGET.uid, true, true, true);
        check(s.focus(true, foreign).isEmpty(), "foreign task focus request");
        Command again = s.focus(true, seen(t, false)).get(0);
        check(!s.focused(new TaskObservation(t, 10124, true, true, true), again.sequence), "foreign top UID focus ACK");
        s.focus(false, seen(t, true)); Command latest = s.focus(true, seen(t, false)).get(0);
        check(!s.focused(seen(t, true), again.sequence), "retired focus ACK revived input");
        check(s.focused(seen(t, true), latest.sequence), "latest focus ACK lost");
        s.key(seen(t, true), 30, true); s.focus(false, foreign);
        check(s.status() == AndroidInsideSession.Status.HOST_UNAVAILABLE && s.needsInputRetirement(), "invalid observation forgot held-input obligation");
        check(s.focus(true, seen(t, true)).isEmpty(), "unverified target resumed old held state");
    }
    private static void resizeFence() {
        AndroidInsideSession s = attached(); TaskLease t = s.task();
        Command focus = s.focus(true, seen(t, false)).get(0); s.focused(seen(t, true), focus.sequence);
        s.pointer(seen(t, true), 100, 80);
        s.button(seen(t, true), 1, true);
        List<Command> resize = s.resize(800, 600, 200, seen(t, true), 20);
        Geometry next = new Geometry(2, 800, 600, 200);
        check(resize.size() == 2 && resize.get(0).action == Action.RELEASE_ALL, "resize carried held input");
        check(resize.get(1).action == Action.RESIZE, "resize command missing");
        check(s.releasedInputs(seen(t, true), resize.get(0).sequence), "resize held-input retirement ACK lost");
        check(s.pointer(seen(t, true), 10, 10) == null, "input during resize");
        check(!s.resized(t, G, 21), "old resize ACK accepted");
        check(!s.admit(new Frame(t, G, 1, 2560, 1228800, RGBA8888), seen(t, false)), "old geometry frame accepted");
        check(s.resized(t, next, 21), "exact resize ACK rejected");
        check(!s.focused(seen(t, true), focus.sequence), "resize re-enabled input without new focus request");
        Command nextFocus = s.focus(true, seen(t, false)).get(0);
        check(s.focused(seen(t, true), nextFocus.sequence), "fresh focus failed after resize");
        check(s.pointer(seen(t, true), 799, 599) != null, "new extent unavailable");
    }
    private static void frameBackpressure() {
        AndroidInsideSession s = attached(); TaskLease t = s.task();
        Frame first = new Frame(t, G, 1, 2560, 1228800, RGBA8888);
        check(!s.admit(first, new TaskObservation(t, 10124, true, true, false)), "foreign top UID pixels admitted");
        check(!s.admit(first, new TaskObservation(t, TARGET.uid, false, true, false)), "invisible target pixels admitted");
        check(s.admit(first, seen(t, false)), "first frame rejected");
        check(!s.admit(new Frame(t, G, 2, 2560, 1228800, RGBA8888), seen(t, false)), "unbounded in-flight frame admitted");
        check(!s.frameReleased(t, G, 2), "wrong frame ACK cleared pending");
        check(s.frameReleased(t, G, 1), "exact release ACK lost");
        check(!s.admit(first, seen(t, false)), "repeated frame sequence admitted");
        check(s.admit(new Frame(t, G, 2, 2560, 1228800, RGBA8888), seen(t, false)), "dropped candidate advanced sequence");
        check(!s.frameReleased(t, new Geometry(2, 640, 480, 160), 2), "wrong epoch frame ACK");
    }
    private static void connectionAndClose() {
        AndroidInsideSession s = attached(); TaskLease old = s.task();
        check(!s.backendLost(2), "foreign disconnect retired owner");
        check(s.backendLost(1) && s.status() == AndroidInsideSession.Status.HOST_UNAVAILABLE, "disconnect unavailable state missing");
        check(s.open(peer(1), 30) == null, "old backend generation reopened");
        Command reopen = s.open(peer(2), 30); TaskLease fresh = lease(reopen, 43, 8);
        check(!s.attached(old, G, 31), "retired attach accepted");
        check(s.attached(fresh, G, 31), "fresh attach failed");
        check(!s.admit(new Frame(old, G, 1, 2560, 1228800, RGBA8888), seen(fresh, false)), "retired frame admitted");
        Command close = s.close(40);
        check(close.action == Action.CLOSE && close.taskId == 43 && close.displayId == 8, "close lost exact resource IDs");
        check(!s.closed(old.stamp, 42, 7, true, true), "retired cleanup ACK closed fresh window");
        check(!s.closed(fresh.stamp, 43, 8, false, true), "partial cleanup called closed");
        check(s.closed(fresh.stamp, 43, 8, true, true), "exact cleanup ACK rejected");
        check(s.status() == AndroidInsideSession.Status.CLOSED && s.open(peer(3), 50) == null, "closed window reopened");
    }
    private static void borrowedFrameRetirement() {
        AndroidInsideSession s = attached(); TaskLease old = s.task();
        check(s.admit(new Frame(old, G, 1, 2560, 1228800, RGBA8888), seen(old, false)), "old borrowed frame rejected");
        s.resize(800, 600, 200, seen(old, false), 20); Geometry next = new Geometry(2, 800, 600, 200);
        check(s.resized(old, next, 21), "resize with outstanding old payload failed");
        Frame resized = new Frame(old, next, 2, 3200, 1920000, RGBA8888);
        check(!s.admit(resized, seen(old, false)) && s.pendingFrame() == 1, "resize forgot borrowed payload");
        check(s.frameReleased(old, G, 1), "old geometry payload could not retire");
        check(s.admit(resized, seen(old, false)), "new geometry frame blocked after retirement");
        s.backendLost(1); Command reopen = s.open(peer(2), 30); TaskLease fresh = lease(reopen, 43, 8);
        check(s.attached(fresh, next, 31), "fresh lease unavailable with retiring old payload");
        Frame current = new Frame(fresh, next, 1, 3200, 1920000, RGBA8888);
        check(!s.admit(current, seen(fresh, false)) && s.pendingFrame() == 2, "backend loss forgot borrowed payload");
        check(s.frameReleased(old, next, 2), "retired backend payload could not retire");
        check(s.admit(current, seen(fresh, false)), "fresh frame unavailable after old retirement");
        check(!s.frameReleased(old, next, 2) && s.pendingFrame() == 1, "old ACK cleared fresh payload");
        s.close(40); check(s.closed(fresh.stamp, 43, 8, true, true), "remote removal receipt lost");
        check(s.status() == AndroidInsideSession.Status.CLOSING, "close forgot local borrowed payload");
        check(s.frameReleased(fresh, next, 1) && s.status() == AndroidInsideSession.Status.CLOSED,
            "fully retired close did not finish");
    }
    private static void deadlinesAndBounds() {
        AndroidInsideSession s = session(); Command open = s.open(peer(1), 10);
        check(!s.expire(10 + AndroidInsideSession.ATTACH_TIMEOUT_NS - 1), "early attach timeout");
        check(s.expire(10 + AndroidInsideSession.ATTACH_TIMEOUT_NS), "attach deadline was not bounded");
        check(!s.attached(lease(open, 42, 7), G, 10 + AndroidInsideSession.ATTACH_TIMEOUT_NS), "late attach restored retired operation");
        rejected(() -> new BackendIdentity(10330, 1234, 999, 1, REQUIRED_CAPABILITIES, new HashSet<>(Arrays.asList(30))));
        rejected(() -> new BackendIdentity(2000, 1234, 999, 1, REQUIRED_CAPABILITIES & ~TARGETED_INPUT, new HashSet<>(Arrays.asList(30))));
        rejected(() -> new Geometry(1, 4097, 480, 160));
        rejected(() -> new Target("org.example/.Main\nother", 10123));
        rejected(() -> new Frame(lease(open, 42, 7), G, 1, 2559, 1228320, RGBA8888));
        rejected(() -> new Frame(lease(open, 42, 7), G, 1, Integer.MAX_VALUE, Long.MAX_VALUE, RGBA8888));
        rejected(() -> new AndroidInsideSession(TOKEN, "bad-window", TARGET, G));
    }
    private static void controlCodec() throws Exception {
        Command open = session().open(peer(1), 10);
        Command parsed = decode(encode(open));
        check(parsed.action == Action.OPEN && parsed.stamp.same(open.stamp) && parsed.target.same(TARGET), "control roundtrip lost authority");
        byte[] bytes = encode(open);
        rejected(() -> decode(Arrays.copyOf(bytes, bytes.length - 1)));
        rejected(() -> decode(new byte[MAX_CONTROL_BYTES + 1]));
        byte[] extra = Arrays.copyOf(bytes, bytes.length + 1);
        rejected(() -> decode(extra));
        byte[] changed = bytes.clone(); changed[0] = 0;
        rejected(() -> decode(changed));
    }
    private static void rejected(Throwing task) {
        try { task.run(); throw new AssertionError("malformed value accepted"); }
        catch (IllegalArgumentException | java.io.IOException expected) { cases++; }
        catch (Exception unexpected) { throw new AssertionError(unexpected); }
    }
    private interface Throwing { void run() throws Exception; }
    private static void check(boolean value, String message) { cases++; if (!value) throw new AssertionError(message); }
}
