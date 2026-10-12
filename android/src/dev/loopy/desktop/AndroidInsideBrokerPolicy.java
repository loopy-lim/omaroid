package dev.loopy.desktop;

import java.util.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;
import static dev.loopy.desktop.AndroidInsideProtocol.require;

/** One socket's serialized shell-side policy. Android operations and fresh observations belong to its adapter. */
public final class AndroidInsideBrokerPolicy {
    public enum Status { READY, OPENING, ACTIVE, RESIZING, CLOSING, CLOSED, UNAVAILABLE }
    public static final class Rejected extends Exception {
        public final ErrorCode code;
        Rejected(ErrorCode code) { super(code.name()); this.code = code; }
    }
    public final int appUid, peerPid; public final long peerBirth, generation;
    private final String session;
    private final Set<Integer> allowedKeys, keys = new HashSet<>(), buttons = new HashSet<>();
    private Stamp stamp; private Target target; private TaskLease task; private Geometry geometry;
    private Command pending; private Frame pendingFrame;
    private Status status = Status.READY;
    private long lastCommand, lastFrame;
    private boolean focused, inputUncertain, resourcesRemoved;

    /** Supply actual socket credentials and a verified live PID birth, never fields from a client packet. */
    public AndroidInsideBrokerPolicy(String session, long generation, int expectedAppUid, int peerUid,
            int peerPid, long peerBirth, Set<Integer> safeEvdevKeys) {
        new Stamp(session, "00000000000000000000000000000000", generation);
        require(expectedAppUid > 0 && expectedAppUid != 2000 && peerUid == expectedAppUid
            && peerPid > 0 && peerBirth > 0, "inside-consumer-peer");
        BackendIdentity bounded = new BackendIdentity(2000, 1, 1, generation, 127, safeEvdevKeys);
        this.session = session; this.generation = generation; appUid = expectedAppUid;
        this.peerPid = peerPid; this.peerBirth = peerBirth; allowedKeys = bounded.keys;
    }
    public Status status() { return status; }
    public TaskLease task() { return task; }
    public Geometry geometry() { return geometry; }
    public Frame pendingFrame() { return pendingFrame; }
    public int heldKeys() { return keys.size(); }
    public int heldButtons() { return buttons.size(); }
    public boolean needsInputRetirement() { return inputUncertain || !keys.isEmpty() || !buttons.isEmpty(); }
    public boolean closing() { return status == Status.CLOSING; }

    /** resolvedLauncher is a fresh exported/enabled MAIN+LAUNCHER PM result, required for either open action. */
    public void accept(Command value, Target resolvedLauncher, TaskObservation observed) throws Rejected {
        if (value == null) reject(ErrorCode.MALFORMED);
        if (pending != null) reject(ErrorCode.OPERATION_PENDING);
        if (status == Status.CLOSED || status == Status.CLOSING) reject(ErrorCode.HOST_UNAVAILABLE);
        if (!session.equals(value.stamp.session) || value.stamp.generation != generation
                || stamp != null && !stamp.same(value.stamp)) reject(ErrorCode.SESSION_MISMATCH);
        if (lastCommand == Long.MAX_VALUE || value.sequence != lastCommand + 1) reject(ErrorCode.STALE_SEQUENCE);
        if (value.action.opens()) {
            if (status != Status.READY) reject(ErrorCode.HOST_UNAVAILABLE);
            if (!value.target.same(resolvedLauncher)) reject(ErrorCode.TARGET_UNAVAILABLE);
            if (value.geometry.epoch != 1) reject(ErrorCode.GEOMETRY_MISMATCH);
            stamp = value.stamp; target = resolvedLauncher; geometry = value.geometry;
            status = Status.OPENING;
        } else {
            if (task == null || target == null || !target.same(value.target)
                    || task.taskId != value.taskId || task.displayId != value.displayId) reject(ErrorCode.TASK_MISMATCH);
            if (value.action == Action.CLOSE) {
                if (!geometry.same(value.geometry)) reject(ErrorCode.GEOMETRY_MISMATCH);
                status = Status.CLOSING; focused = false;
            } else {
                if (status != Status.ACTIVE) reject(ErrorCode.HOST_UNAVAILABLE);
                current(observed);
                if (value.action == Action.RESIZE) {
                    if (geometry.epoch == Long.MAX_VALUE || value.geometry.epoch != geometry.epoch + 1)
                        reject(ErrorCode.GEOMETRY_MISMATCH);
                    status = Status.RESIZING; focused = false;
                } else {
                    if (!geometry.same(value.geometry)) reject(ErrorCode.GEOMETRY_MISMATCH);
                    validateInput(value, observed);
                }
            }
        }
        lastCommand = value.sequence; pending = value;
        // A failed call may already have injected DOWN. Reserve its release obligation before calling Android.
        if (value.action == Action.KEY && value.pressed) keys.add(value.code);
        if (value.action == Action.POINTER_BUTTON && value.pressed) buttons.add(value.code);
    }
    public Message opened(TaskObservation actual, Geometry actualGeometry) throws Rejected {
        if (pending == null || !pending.action.opens() || status != Status.OPENING) reject(ErrorCode.OPERATION_PENDING);
        if (actual == null || !stamp.same(actual.task.stamp) || !target.same(actual.task.target)
                || actual.topUid != target.uid || !actual.visible || !actual.running) invalid(ErrorCode.TARGET_UNAVAILABLE);
        if (!geometry.same(actualGeometry)) invalid(ErrorCode.GEOMETRY_MISMATCH);
        task = actual.task; status = Status.ACTIVE; focused = false;
        long sequence = pending.sequence; pending = null; return Message.opened(actual, geometry, sequence);
    }
    /** Call only after the exact Android operation succeeded; actual is re-read after that operation. */
    public Message committed(TaskObservation actual, Geometry actualGeometry, boolean inputsReleased) throws Rejected {
        if (pending == null || pending.action.opens() || pending.action == Action.CLOSE) reject(ErrorCode.OPERATION_PENDING);
        current(actual);
        if (!pending.geometry.same(actualGeometry)) invalid(ErrorCode.GEOMETRY_MISMATCH);
        Action action = pending.action;
        if (action == Action.FOCUS) {
            if (pending.pressed && !actual.focused) invalid(ErrorCode.FOCUS_REQUIRED);
            if (!pending.pressed && needsInputRetirement() && !inputsReleased) invalid(ErrorCode.CLEANUP_PENDING);
            if (!pending.pressed && inputsReleased) clearInputs();
            focused = pending.pressed;
        } else if (action == Action.RESIZE) {
            if (needsInputRetirement() && !inputsReleased) invalid(ErrorCode.CLEANUP_PENDING);
            if (inputsReleased) clearInputs(); geometry = actualGeometry; status = Status.ACTIVE; focused = false;
        } else if (action == Action.RELEASE_ALL) {
            if (!inputsReleased) invalid(ErrorCode.CLEANUP_PENDING); clearInputs();
        } else {
            if (!focused || !actual.focused) invalid(ErrorCode.FOCUS_REQUIRED);
            if (action == Action.KEY && !pending.pressed) keys.remove(pending.code);
            if (action == Action.POINTER_BUTTON && !pending.pressed) buttons.remove(pending.code);
        }
        long sequence = pending.sequence; pending = null; return Message.ack(actual, geometry, sequence, inputsReleased);
    }
    /** No retry with guessed task/focus. Preserve held obligations and any old payload for owned cleanup. */
    public void failed() {
        inputUncertain |= pending != null && isInjection(pending.action);
        pending = null; focused = false;
        if (status != Status.CLOSING && status != Status.CLOSED) status = Status.UNAVAILABLE;
    }
    /** EOF/death starts owned cleanup, never an injection into a newly focused or default-display task. */
    public void retire() { failed(); status = Status.CLOSING; }
    public Message closed(boolean taskRemoved, boolean displayRemoved, boolean inputsReleased) throws Rejected {
        if (status != Status.CLOSING || stamp == null) reject(ErrorCode.OPERATION_PENDING);
        if (inputsReleased) clearInputs();
        resourcesRemoved = taskRemoved && displayRemoved && inputsReleased;
        if (resourcesRemoved) { pending = null; focused = false; if (pendingFrame == null) status = Status.CLOSED; }
        return Message.closed(stamp, task == null ? 0 : task.taskId, task == null ? 0 : task.displayId,
            taskRemoved, displayRemoved, inputsReleased);
    }
    /** Validate source before capture/copy. Adapter serializes capture with its current owned-task observation. */
    public boolean offerFrame(Frame frame, TaskObservation actual) {
        if (status != Status.ACTIVE || pending != null || frame == null || pendingFrame != null || frame.sequence <= lastFrame
                || task == null || !task.same(frame.task) || !geometry.same(frame.geometry)) return false;
        try { current(actual); } catch (Rejected unsafe) { return false; }
        pendingFrame = frame; lastFrame = frame.sequence; return true;
    }
    /** Only this immutable old snapshot can retire an in-flight payload, including after resize or close. */
    public boolean releaseFrame(FrameRelease release) {
        if (pendingFrame == null || release == null || release.sequence != pendingFrame.sequence
                || !pendingFrame.task.same(release.task) || !pendingFrame.geometry.same(release.geometry)) return false;
        pendingFrame = null; if (resourcesRemoved) status = Status.CLOSED; return true;
    }
    /** Adapter calls only after the entire authenticated connection FD is shut down and closed.
     * This abandons this server's CPU stream copy; EOF/SHUT_WR alone and borrowed Wayland buffers do not qualify. */
    public boolean abandonFramesAfterDisconnect() {
        if (status != Status.CLOSING) return false;
        pendingFrame = null; if (resourcesRemoved) status = Status.CLOSED; return true;
    }
    private void validateInput(Command value, TaskObservation actual) throws Rejected {
        switch (value.action) {
            case FOCUS: case RELEASE_ALL: return;
            case POINTER_MOVE: case SCROLL: break;
            case POINTER_BUTTON:
                if (value.pressed == buttons.contains(value.code)) reject(ErrorCode.INPUT_REJECTED); break;
            case KEY:
                if (!allowedKeys.contains(value.code) || value.pressed == keys.contains(value.code)
                        || value.pressed && keys.size() >= 64) reject(ErrorCode.INPUT_REJECTED); break;
            case KEY_REPEAT:
                if (!allowedKeys.contains(value.code) || !keys.contains(value.code)) reject(ErrorCode.INPUT_REJECTED); break;
            default: reject(ErrorCode.MALFORMED);
        }
        if (!focused || !actual.focused) invalid(ErrorCode.FOCUS_REQUIRED);
    }
    private void current(TaskObservation actual) throws Rejected {
        if (actual == null) invalid(ErrorCode.TARGET_UNAVAILABLE);
        if (task == null || !task.same(actual.task)) invalid(ErrorCode.TASK_MISMATCH);
        if (actual.topUid != target.uid || !actual.visible || !actual.running) invalid(ErrorCode.TARGET_UNAVAILABLE);
    }
    private static boolean isInjection(Action action) {
        return action == Action.KEY || action == Action.KEY_REPEAT || action == Action.POINTER_BUTTON
            || action == Action.POINTER_MOVE || action == Action.SCROLL || action == Action.RELEASE_ALL;
    }
    private void clearInputs() { keys.clear(); buttons.clear(); inputUncertain = false; }
    private void invalid(ErrorCode code) throws Rejected { failed(); throw new Rejected(code); }
    private static void reject(ErrorCode code) throws Rejected { throw new Rejected(code); }
}
