package dev.loopy.desktop;

import java.util.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;

/** Real pure policy transitions, without simulating privilege or an Android task. */
public final class AndroidInsideBrokerPolicyTests {
    static final Stamp S = new Stamp("session-123", "0123456789abcdef0123456789abcdef", 7);
    static final Target T = new Target("org.example/.Main", 10123);
    static final Geometry G = new Geometry(1, 4, 3, 160);
    static final TaskLease L = new TaskLease(S, T, 42, 9);
    static int checks;
    public static void main(String[] ignored) throws Exception {
        credentialsAndOpen(); inputAndFailure(); resizeRetirement(); exactClose(); logicalFocusAndDisconnect();
        System.out.println("PASS inside broker policy: " + checks + " assertions");
    }
    static AndroidInsideBrokerPolicy fresh() {
        return new AndroidInsideBrokerPolicy(S.session, 7, 10330, 10330, 1234, 999, new HashSet<>(Arrays.asList(1, 30, 88)));
    }
    static Command cmd(long seq, Action action, Geometry g, int x, int y, int code, boolean down) {
        return new Command(S, seq, action, T, action == Action.OPEN ? 0 : 42, action == Action.OPEN ? 0 : 9, g, x, y, code, down);
    }
    static TaskObservation seen(boolean focused) { return new TaskObservation(L, T.uid, true, true, focused); }
    static AndroidInsideBrokerPolicy opened() throws Exception {
        AndroidInsideBrokerPolicy p = fresh(); p.accept(cmd(1, Action.OPEN, G, 0, 0, 0, false), T, null);
        check(p.opened(seen(false), G).type == Type.OPENED, "opened response"); return p;
    }
    static AndroidInsideBrokerPolicy focused() throws Exception {
        AndroidInsideBrokerPolicy p = opened(); p.accept(cmd(2, Action.FOCUS, G, 0, 0, 0, true), null, seen(false));
        p.committed(seen(true), G, false); return p;
    }
    static void credentialsAndOpen() throws Exception {
        invalid(() -> new AndroidInsideBrokerPolicy(S.session, 7, 10330, 2000, 1, 2, Collections.emptySet()));
        AndroidInsideBrokerPolicy p = fresh();
        denied(ErrorCode.TARGET_UNAVAILABLE, () -> p.accept(cmd(1, Action.OPEN, G, 0, 0, 0, false), new Target("org.other/.Main", 10124), null));
        p.accept(cmd(1, Action.OPEN, G, 0, 0, 0, false), T, null);
        denied(ErrorCode.OPERATION_PENDING, () -> p.accept(cmd(2, Action.OPEN, G, 0, 0, 0, false), T, null));
        denied(ErrorCode.TARGET_UNAVAILABLE, () -> p.opened(new TaskObservation(L, 10124, true, true, false), G));
        check(p.status() == AndroidInsideBrokerPolicy.Status.UNAVAILABLE, "foreign opened observation must retire");
        AndroidInsideBrokerPolicy a = opened();
        denied(ErrorCode.STALE_SEQUENCE, () -> a.accept(cmd(3, Action.FOCUS, G, 0, 0, 0, true), null, seen(false)));
        Stamp other = new Stamp(S.session, "abcdef0123456789abcdef0123456789", 7);
        denied(ErrorCode.SESSION_MISMATCH, () -> a.accept(new Command(other, 2, Action.FOCUS, T, 42, 9, G, 0, 0, 0, true), null, seen(false)));
        denied(ErrorCode.FOCUS_REQUIRED, () -> a.accept(cmd(2, Action.KEY, G, 0, 0, 30, true), null, seen(true)));
    }
    static void inputAndFailure() throws Exception {
        AndroidInsideBrokerPolicy p = focused();
        p.accept(cmd(3, Action.POINTER_MOVE, G, 1, 1, 0, false), null, seen(true)); p.committed(seen(true), G, false);
        for (int i = 1; i <= 5; i++) {
            p.accept(cmd(3 + i, Action.POINTER_BUTTON, G, 1, 1, i, true), null, seen(true)); p.committed(seen(true), G, false);
        }
        check(p.heldButtons() == 5 && p.needsInputRetirement(), "five button obligations");
        denied(ErrorCode.INPUT_REJECTED, () -> p.accept(cmd(9, Action.POINTER_BUTTON, G, 1, 1, 1, true), null, seen(true)));
        p.accept(cmd(9, Action.KEY, G, 0, 0, 30, true), null, seen(true)); p.committed(seen(true), G, false);
        p.accept(cmd(10, Action.KEY_REPEAT, G, 0, 0, 30, true), null, seen(true)); p.committed(seen(true), G, false);
        denied(ErrorCode.INPUT_REJECTED, () -> p.accept(cmd(11, Action.KEY_REPEAT, G, 0, 0, 88, true), null, seen(true)));
        p.accept(new Command(S, 11, Action.SCROLL, T, 42, 9, G, 1, 1, 0, false, 120, -240), null, seen(true)); p.committed(seen(true), G, false);
        TaskObservation foreign = new TaskObservation(new TaskLease(S, T, 43, 9), T.uid, true, true, true);
        denied(ErrorCode.TASK_MISMATCH, () -> p.accept(cmd(12, Action.KEY, G, 0, 0, 30, false), null, foreign));
        check(p.status() == AndroidInsideBrokerPolicy.Status.UNAVAILABLE && p.heldKeys() == 1 && p.heldButtons() == 5,
            "invalid observation forgot cleanup responsibility");
        AndroidInsideBrokerPolicy failing = focused();
        failing.accept(cmd(3, Action.KEY, G, 0, 0, 30, true), null, seen(true)); failing.failed();
        check(failing.needsInputRetirement() && failing.heldKeys() == 1, "possibly injected key was forgotten");
    }
    static void resizeRetirement() throws Exception {
        AndroidInsideBrokerPolicy p = focused(); Frame old = new Frame(L, G, 1, 16, 48, 1);
        check(p.offerFrame(old, seen(true)), "first frame");
        check(!p.offerFrame(new Frame(L, G, 2, 16, 48, 1), seen(true)), "second pending frame");
        Geometry next = new Geometry(2, 8, 3, 160);
        p.accept(cmd(3, Action.RESIZE, next, 0, 0, 0, false), null, seen(true));
        p.committed(seen(false), next, true);
        check(p.pendingFrame() == old, "resize lost old payload");
        check(!p.offerFrame(new Frame(L, next, 2, 32, 96, 1), seen(false)), "unretired old payload allowed new frame");
        check(!p.releaseFrame(new FrameRelease(L, next, 1)), "wrong geometry release");
        check(p.releaseFrame(new FrameRelease(L, G, 1)), "old exact release after resize");
        check(p.offerFrame(new Frame(L, next, 2, 32, 96, 1), seen(false)), "new frame after release");
    }
    static void exactClose() throws Exception {
        AndroidInsideBrokerPolicy p = focused();
        p.accept(cmd(3, Action.KEY, G, 0, 0, 30, true), null, seen(true)); p.committed(seen(true), G, false);
        Frame f = new Frame(L, G, 1, 16, 48, 1); check(p.offerFrame(f, seen(true)), "close pending frame");
        p.accept(cmd(4, Action.CLOSE, G, 0, 0, 0, false), null, null);
        Message partial = p.closed(true, true, false);
        check(!partial.inputsReleased && p.status() == AndroidInsideBrokerPolicy.Status.CLOSING && p.heldKeys() == 1, "partial cleanup claimed closed");
        Message done = p.closed(true, true, true);
        check(done.inputsReleased && p.status() == AndroidInsideBrokerPolicy.Status.CLOSING && p.pendingFrame() == f, "cleanup forgot borrowed frame");
        check(p.releaseFrame(new FrameRelease(L, G, 1)) && p.status() == AndroidInsideBrokerPolicy.Status.CLOSED, "fully retired close");
        check(p.heldKeys() == 0, "cleaned input state retained");
    }
    static void logicalFocusAndDisconnect() throws Exception {
        AndroidInsideBrokerPolicy p = focused();
        p.accept(cmd(3, Action.KEY, G, 0, 0, 30, true), null, seen(true)); p.committed(seen(true), G, false);
        p.accept(cmd(4, Action.FOCUS, G, 0, 0, 0, false), null, seen(true));
        check(p.committed(seen(true), G, true).inputsReleased, "logical focus loss stole display focus");
        denied(ErrorCode.FOCUS_REQUIRED, () -> p.accept(cmd(5, Action.KEY, G, 0, 0, 30, true), null, seen(true)));
        AndroidInsideBrokerPolicy resized = focused(); Geometry next = new Geometry(2, 8, 3, 160);
        resized.accept(cmd(3, Action.RESIZE, next, 0, 0, 0, false), null, seen(true));
        check(resized.committed(seen(true), next, true).geometry.same(next), "resize forced display focus steal");
        AndroidInsideBrokerPolicy gone = focused(); Frame old = new Frame(L, G, 1, 16, 48, 1);
        check(gone.offerFrame(old, seen(true)), "disconnect old frame");
        check(!gone.abandonFramesAfterDisconnect(), "live connection abandoned payload");
        gone.retire(); check(gone.closed(true, true, true).inputsReleased, "disconnect cleanup receipt");
        check(gone.abandonFramesAfterDisconnect() && gone.status() == AndroidInsideBrokerPolicy.Status.CLOSED,
            "authenticated closed socket could not abandon local payload");
        check(!gone.releaseFrame(new FrameRelease(L, G, 1)), "abandoned payload ACK revived old lease");
    }
    interface Throwing { void run() throws Exception; }
    static void denied(ErrorCode code, Throwing task) throws Exception {
        try { task.run(); throw new AssertionError("unsafe operation admitted"); }
        catch (AndroidInsideBrokerPolicy.Rejected expected) { check(expected.code == code, "wrong rejection " + expected.code); }
    }
    static void invalid(Throwing task) throws Exception {
        try { task.run(); throw new AssertionError("bad identity accepted"); } catch (IllegalArgumentException expected) { checks++; }
    }
    static void check(boolean value, String reason) { checks++; if (!value) throw new AssertionError(reason); }
}
