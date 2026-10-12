package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import static dev.loopy.desktop.AndroidInsideProtocol.require;

/** One real Wayland window's host lease. Call from one serialized owner, never the UI render loop. */
public final class AndroidInsideSession {
    public static final long ATTACH_TIMEOUT_NS = 15_000_000_000L,
        RESIZE_TIMEOUT_NS = 5_000_000_000L, CLOSE_TIMEOUT_NS = 5_000_000_000L;
    public enum Status { HOST_UNAVAILABLE, ATTACHING, ACTIVE, RESIZING, CLOSING, CLOSED }
    public enum Reason { NO_BACKEND, NONE, BACKEND_LOST, TARGET_UNAVAILABLE, ATTACH_TIMEOUT, RESIZE_TIMEOUT, CLOSE_TIMEOUT }
    private final String session, window;
    private final Target target;
    private final Set<Integer> keys = new HashSet<>(), buttons = new HashSet<>();
    private Geometry geometry;
    private BackendIdentity backend;
    private Stamp stamp;
    private TaskLease task;
    private Frame pendingPayload;
    private Status status = Status.HOST_UNAVAILABLE;
    private Reason reason = Reason.NO_BACKEND;
    private long generation, commandSequence, lastFrame, deadline, focusSequence, releaseSequence;
    private boolean focusRequested, hasFocus, pointerKnown, closeRequested, retirementRequired, remoteClosed;
    private int x, y;

    public AndroidInsideSession(String session, String window, Target target, Geometry geometry) {
        new Stamp(session, window, 1);
        require(target != null && geometry != null && geometry.epoch == 1, "inside-initial-target");
        this.session = session; this.window = window; this.target = target; this.geometry = geometry;
    }
    public Status status() { return status; }
    public Reason reason() { return reason; }
    public TaskLease task() { return task; }
    public Geometry geometry() { return geometry; }
    public long pendingFrame() { return pendingPayload == null ? 0 : pendingPayload.sequence; }
    public boolean needsInputRetirement() { return retirementRequired; }

    /** Fresh admission includes prior broker-resource cleanup. No old input or task is reattached. */
    public Command open(BackendIdentity peer, long nowNs) {
        time(nowNs);
        if (peer == null || closeRequested || status != Status.HOST_UNAVAILABLE || peer.generation <= generation)
            return null;
        long limit = end(nowNs, ATTACH_TIMEOUT_NS);
        backend = peer; generation = peer.generation;
        stamp = new Stamp(session, window, generation); task = null;
        clearInputs(); retirementRequired = false; releaseSequence = 0; lastFrame = 0;
        status = Status.ATTACHING; reason = Reason.NONE; deadline = limit;
        return command(Action.OPEN, 0, 0, 0, false);
    }
    /** The adapter must verify actual base intent/component, UID, owned display and task before this call. */
    public boolean attached(TaskLease lease, Geometry actual, long nowNs) {
        if (expire(nowNs) || status != Status.ATTACHING || !requested(lease) || !geometry.same(actual)) return false;
        task = lease; status = Status.ACTIVE; deadline = 0; return true;
    }
    public boolean backendLost(long lostGeneration) {
        if (stamp == null || lostGeneration != generation || status == Status.CLOSED || backend == null) return false;
        retirementRequired |= task != null;
        backend = null; clearInputs(); deadline = 0;
        status = Status.HOST_UNAVAILABLE; reason = Reason.BACKEND_LOST; return true;
    }
    /** Request display focus; only a subsequent observed focus ACK enables keyboard/button input. */
    public List<Command> focus(boolean value, TaskObservation observed) {
        if (status != Status.ACTIVE || !current(observed)) {
            if (!value && status == Status.ACTIVE) {
                retirementRequired |= !keys.isEmpty() || !buttons.isEmpty() || releaseSequence != 0;
                focusRequested = hasFocus = pointerKnown = false; focusSequence = 0;
                status = Status.HOST_UNAVAILABLE; reason = Reason.TARGET_UNAVAILABLE;
            }
            return Collections.emptyList();
        }
        if (value && (focusRequested || retirementRequired)) return Collections.emptyList();
        List<Command> result = new ArrayList<>();
        if (!value) release(result);
        focusRequested = value; hasFocus = false;
        Command focus = command(Action.FOCUS, 0, 0, 0, value);
        focusSequence = value ? focus.sequence : 0; result.add(focus); return result;
    }
    public boolean focused(TaskObservation observed, long requestSequence) {
        if (status != Status.ACTIVE || retirementRequired || !focusRequested || focusSequence == 0
                || requestSequence != focusSequence || !current(observed) || !observed.focused) return false;
        hasFocus = true; focusSequence = 0; return true;
    }
    public boolean releasedInputs(TaskObservation observed, long requestSequence) {
        if (!retirementRequired || releaseSequence == 0 || requestSequence != releaseSequence || !current(observed))
            return false;
        releaseSequence = 0; retirementRequired = false; return true;
    }
    public Command pointer(TaskObservation observed, int nextX, int nextY) {
        if (!input(observed) || nextX < 0 || nextX >= geometry.width || nextY < 0 || nextY >= geometry.height)
            return null;
        x = nextX; y = nextY; pointerKnown = true;
        return command(Action.POINTER_MOVE, x, y, 0, false);
    }
    public Command button(TaskObservation observed, int button, boolean pressed) {
        if (!input(observed) || !pointerKnown || button < 1 || button > 5
                || pressed == buttons.contains(button)) return null;
        if (pressed) buttons.add(button); else buttons.remove(button);
        return command(Action.POINTER_BUTTON, x, y, button, pressed);
    }
    /** Linux evdev key domain. The verified broker advertises only keys it safely maps to its owned display. */
    public Command key(TaskObservation observed, int code, boolean pressed) {
        if (!input(observed) || !backend.keys.contains(code) || pressed == keys.contains(code)
                || pressed && keys.size() >= 64) return null;
        if (pressed) keys.add(code); else keys.remove(code);
        return command(Action.KEY, 0, 0, code, pressed);
    }
    public Command repeat(TaskObservation observed, int code) {
        if (!input(observed) || !backend.keys.contains(code) || !keys.contains(code)) return null;
        return command(Action.KEY_REPEAT, 0, 0, code, true);
    }
    public Command scroll(TaskObservation observed, int horizontal, int vertical) {
        if (!input(observed) || !pointerKnown || horizontal == 0 && vertical == 0
                || horizontal < -120000 || horizontal > 120000 || vertical < -120000 || vertical > 120000) return null;
        require(commandSequence < Long.MAX_VALUE, "inside-command-limit");
        return new Command(stamp, ++commandSequence, Action.SCROLL, target, task.taskId, task.displayId,
            geometry, x, y, 0, false, horizontal, vertical);
    }
    /** A resize retires the old buffers and held input before changing display geometry. */
    public List<Command> resize(int width, int height, int density, TaskObservation observed, long nowNs) {
        time(nowNs);
        if (status != Status.ACTIVE || !current(observed)) return Collections.emptyList();
        if (geometry.width == width && geometry.height == height && geometry.density == density)
            return Collections.emptyList();
        require(geometry.epoch < Long.MAX_VALUE, "inside-geometry-limit");
        Geometry next = new Geometry(geometry.epoch + 1, width, height, density);
        long limit = end(nowNs, RESIZE_TIMEOUT_NS);
        List<Command> result = new ArrayList<>(); release(result);
        clearInputs(); geometry = next;
        status = Status.RESIZING; deadline = limit;
        result.add(command(Action.RESIZE, 0, 0, 0, false)); return result;
    }
    public boolean resized(TaskLease lease, Geometry actual, long nowNs) {
        if (expire(nowNs) || status != Status.RESIZING || !sameTask(lease) || !geometry.same(actual)) return false;
        status = Status.ACTIVE; deadline = 0; return true;
    }
    /** Admit before payload allocation/copy. Exactly one payload may await its buffer-retirement ACK. */
    public boolean admit(Frame frame, TaskObservation observed) {
        if (status != Status.ACTIVE || frame == null || pendingPayload != null || !sameTask(frame.task)
                || !current(observed) || !geometry.same(frame.geometry) || frame.sequence <= lastFrame) return false;
        lastFrame = frame.sequence; pendingPayload = frame; return true;
    }
    /** ACK after copying into separate viewer storage, or wl_buffer.release if it borrows this payload.
     * Neither a socket write nor wl_surface.frame alone retires payload ownership or proves presentation. */
    public boolean frameReleased(TaskLease lease, Geometry actual, long sequence) {
        if (pendingPayload == null || sequence != pendingPayload.sequence
                || !pendingPayload.task.same(lease) || !pendingPayload.geometry.same(actual)) return false;
        pendingPayload = null;
        if (remoteClosed) { status = Status.CLOSED; reason = Reason.NONE; deadline = 0; }
        return true;
    }
    /** No resource is called CLOSED until its exact removal receipt is confirmed. */
    public Command close(long nowNs) {
        time(nowNs);
        if (closeRequested || status == Status.CLOSED) return null;
        long limit = end(nowNs, CLOSE_TIMEOUT_NS);
        closeRequested = true; retirementRequired |= task != null; clearInputs();
        if (stamp == null) { status = Status.CLOSED; reason = Reason.NONE; return null; }
        status = Status.CLOSING; deadline = limit;
        return backend == null ? null : command(Action.CLOSE, 0, 0, 0, false);
    }
    /** Cleanup authority belongs to the adapter; never construct this receipt from unverified JSON. */
    public boolean closed(Stamp owner, int taskId, int displayId, boolean taskRemoved, boolean displayRemoved) {
        if (!closeRequested || status == Status.CLOSED || stamp == null || !stamp.same(owner)
                || !taskRemoved || !displayRemoved) return false;
        if (task == null ? taskId != 0 || displayId != 0 : task.taskId != taskId || task.displayId != displayId)
            return false;
        task = null; backend = null; clearInputs(); remoteClosed = true;
        retirementRequired = false; releaseSequence = 0;
        status = pendingPayload == null ? Status.CLOSED : deadline == 0 ? Status.HOST_UNAVAILABLE : Status.CLOSING;
        reason = status == Status.HOST_UNAVAILABLE ? Reason.CLOSE_TIMEOUT : Reason.NONE;
        if (status == Status.CLOSED) deadline = 0;
        return true;
    }
    public boolean expire(long nowNs) {
        time(nowNs);
        if (deadline == 0 || nowNs < deadline) return false;
        Reason failure = status == Status.ATTACHING ? Reason.ATTACH_TIMEOUT
            : status == Status.RESIZING ? Reason.RESIZE_TIMEOUT : Reason.CLOSE_TIMEOUT;
        retirementRequired |= task != null; clearInputs(); deadline = 0;
        status = Status.HOST_UNAVAILABLE; reason = failure; return true;
    }
    private boolean requested(TaskLease lease) {
        return backend != null && lease != null && stamp.same(lease.stamp) && target.same(lease.target);
    }
    private boolean sameTask(TaskLease lease) { return task != null && task.same(lease) && requested(lease); }
    private boolean current(TaskObservation observed) {
        return observed != null && sameTask(observed.task) && observed.topUid == target.uid
            && observed.visible && observed.running;
    }
    private boolean input(TaskObservation observed) {
        return status == Status.ACTIVE && !retirementRequired && focusRequested && hasFocus
            && current(observed) && observed.focused;
    }
    private void release(List<Command> result) {
        if (!keys.isEmpty() || !buttons.isEmpty()) {
            Command release = command(Action.RELEASE_ALL, 0, 0, 0, false);
            releaseSequence = release.sequence; retirementRequired = true; result.add(release);
        }
        clearInputs();
    }
    private void clearInputs() {
        keys.clear(); buttons.clear(); focusRequested = hasFocus = pointerKnown = false; focusSequence = 0; x = y = 0;
    }
    private Command command(Action action, int x, int y, int code, boolean pressed) {
        require(commandSequence < Long.MAX_VALUE, "inside-command-limit");
        return new Command(stamp, ++commandSequence, action, target, task == null ? 0 : task.taskId,
            task == null ? 0 : task.displayId, geometry, x, y, code, pressed);
    }
    private static void time(long value) { require(value > 0, "inside-monotonic-time"); }
    private static long end(long now, long duration) {
        require(now <= Long.MAX_VALUE - duration, "inside-deadline-limit"); return now + duration;
    }
}
