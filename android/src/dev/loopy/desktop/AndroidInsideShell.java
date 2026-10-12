package dev.loopy.desktop;
import android.content.Context;
import android.net.Credentials;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Looper;
import android.os.Process;
import android.os.Bundle;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.system.StructStat;
import java.io.ByteArrayInputStream;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;
/** app_process entry point. Only UID2000 serves this session's authenticated app UID. */
public final class AndroidInsideShell {
    enum Stage {
        BOOTSTRAP, HELLO, PEER_CHECK, CLIENT_READ, CLIENT_ADMISSION, FRAME_RETIREMENT,
        TARGET_RESOLVE, TASK_OBSERVE, POLICY_ADMISSION, OPEN_DISPLAY, OPEN_LAUNCH, OPEN_ACK,
        INPUT_RETIRE, RESIZE, FOCUS_ON, FOCUS_OFF, INPUT_APPLY, COMMAND_COMMIT,
        CAPTURE, FRAME_PREPARE, FRAME_OBSERVE, FRAME_WRITE, SOCKET_POLL, CLOSE, CLOSE_FRAME,
        CLEANUP_INPUT, CLEANUP_TASK, CLEANUP_DISPLAY, CLEANUP_FOCUS
    }
    /** Bounded unwrap; ordinary exception messages and stack traces are never inspected. */
    static String failureCode(Throwable failure) {
        for (int depth = 0; depth < 8; depth++) {
            if (failure instanceof AndroidInsideSendGuard.TimeoutFailure) return "inside-send-timeout";
            if (failure instanceof AndroidInsideDisplay.FixedFailure)
                return ((AndroidInsideDisplay.FixedFailure) failure).code;
            if (failure instanceof AndroidInsideTargetGuard.Refused)
                return "target-" + ((AndroidInsideTargetGuard.Refused) failure).reason.name();
            if (failure instanceof AndroidInsideBrokerPolicy.Rejected)
                return "policy-" + ((AndroidInsideBrokerPolicy.Rejected) failure).code.name();
            if ((failure instanceof java.lang.reflect.InvocationTargetException || failure instanceof IOException)
                    && failure.getCause() != null) { failure = failure.getCause(); continue; }
            if (failure instanceof SecurityException) return "platform-security-denied";
            if (failure instanceof ReflectiveOperationException) return "platform-reflection-unavailable";
            if (failure instanceof IllegalStateException) return "platform-illegal-state";
            if (failure instanceof IllegalArgumentException) return "platform-argument";
            if (failure instanceof IOException) return "platform-io";
            if (failure instanceof ErrnoException) return "platform-errno";
            return "platform-exception";
        }
        return "platform-cause-depth";
    }
    static String failureLine(Stage stage, Throwable failure, long sequence) {
        return "LOOPY_INSIDE_FAILURE stage=" + (stage == null ? Stage.BOOTSTRAP : stage).name()
            + " reason=" + failureCode(failure) + " sequence=" + Math.max(0, sequence);
    }
    private final String session;
    private final int appUid;
    private final long generation;
    private final Context context;
    private final BackendIdentity backend;
    private final AndroidInsideFocus focus;
    private final AndroidInsideTaskGroup taskGroup;
    private final Set<String> windows = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<Connection> connections = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Set<Connection> unresolved = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Semaphore permits = new Semaphore(8);
    private volatile boolean stopping, focusClosed, cleanupFailure;
    private Runnable ready = () -> { };
    AndroidInsideShell(String[] args) throws Exception {
        AndroidInsideDisplay.check(args.length == 6 && args[0].equals("--session")
            && args[2].equals("--app-uid") && args[4].equals("--generation"), "inside-arguments");
        session = args[1]; appUid = Integer.parseInt(args[3]); generation = Long.parseLong(args[5]);
        new Stamp(session, "00000000000000000000000000000000", generation);
        taskGroup = new AndroidInsideTaskGroup(session, generation);
        AndroidInsideDisplay.check(Process.myUid() == 2000 && Build.VERSION.SDK_INT == 36
            && appUid >= 10000 && appUid < 100000, "inside-shell-api36");
        context = shellContext();
        AndroidInsideDisplay.check(context.getPackageManager().getApplicationInfo("dev.loopy.desktop", 0).uid == appUid,
            "inside-host-package");
        AndroidInsideInput.checkApis();
        Class<?> tasks = Class.forName("android.app.IActivityTaskManager");
        tasks.getMethod("setFocusedTask", int.class);
        Class.forName("android.app.TaskInfo").getField("isFocused");
        backend = new BackendIdentity(2000, Process.myPid(), birth(Process.myPid(), 2000),
            generation, AndroidInsideProtocol.REQUIRED_CAPABILITIES, AndroidInsideInput.keys());
        focus = new AndroidInsideFocus();
    }
    private static Context shellContext() throws Exception {
        if (Looper.myLooper() == null) Looper.prepareMainLooper();
        Class<?> thread = Class.forName("android.app.ActivityThread");
        Object instance = thread.getMethod("systemMain").invoke(null);
        Context system = (Context) thread.getMethod("getSystemContext").invoke(instance);
        Context shell = system.createPackageContext("com.android.shell", Context.CONTEXT_IGNORE_SECURITY);
        Class<?> impl = Class.forName("android.app.ContextImpl");
        java.lang.reflect.Field info = impl.getDeclaredField("mPackageInfo"); info.setAccessible(true);
        Method create = impl.getDeclaredMethod("createAppContext", thread, Class.forName("android.app.LoadedApk"));
        create.setAccessible(true);
        Context value = (Context) create.invoke(null, instance, info.get(shell));
        AndroidInsideDisplay.check("com.android.shell".equals(value.getPackageName())
            && "com.android.shell".equals(value.getOpPackageName()) && value.getApplicationInfo().uid == 2000
            && value.getAttributionSource().getUid() == 2000
            && "com.android.shell".equals(value.getAttributionSource().getPackageName()), "inside-shell-attribution");
        return value;
    }
    static long parseBirth(byte[] bytes, int pid) throws Exception { return AndroidInsideProc.parseBirth(bytes, pid); }
    static long birth(int pid, int uid) throws Exception { return AndroidInsideProc.birth(pid, uid); }
    static void parseIdentity(byte[] bytes, int pid, int uid) throws Exception { AndroidInsideProc.parseIdentity(bytes, pid, uid); }
    void serve() throws Exception {
        LocalSocket.class.getConstructor(FileDescriptor.class);
        long startupGrace = SystemClock.elapsedRealtime() + 5000; boolean admitted = false;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            stopping = true;
            for (Connection connection : new HashSet<>(connections)) connection.stop();
        }, "inside-stop"));
        try (ExternalProvider provider = new ExternalProvider()) {
            while (!stopping) {
                if (!permits.tryAcquire()) { SystemClock.sleep(25); continue; }
                ParcelFileDescriptor received = null; FileDescriptor owned = null;
                Connection connection = null; boolean transferred = false;
                try {
                    AndroidInsideDisplay.check(birth(Process.myPid(), 2000) == backend.birth,
                        "inside-shell-birth");
                    Bundle response = provider.call("take", authority());
                    if (response == null) { ready.run(); SystemClock.sleep(25); continue; }
                    if (response.containsKey("error")) {
                        AndroidInsideDisplay.check(response.keySet().size() == 1
                            && "HOST_UNAVAILABLE".equals(response.getString("error"))
                            && !admitted && SystemClock.elapsedRealtime() < startupGrace, "inside-provider-unavailable");
                        SystemClock.sleep(25); continue;
                    }
                    ready.run();
                    AndroidInsideDisplay.check(response.keySet().size() == 2 && response.containsKey("fd")
                        && response.containsKey("grant_token"), "inside-grant-shape");
                    received = response.getParcelable("fd", ParcelFileDescriptor.class);
                    String grant = response.getString("grant_token");
                    AndroidInsideDisplay.check(received != null && grant != null
                        && grant.matches("[0-9a-f]{32}"), "inside-grant-token");
                    owned = Os.dup(received.getFileDescriptor());
                    LocalSocket socket = LocalSocket.class.getConstructor(FileDescriptor.class).newInstance(owned);
                    AndroidInsideDisplay.check(socket.getFileDescriptor() == owned, "inside-grant-fd");
                    received.close(); received = null;
                    try { connection = new Connection(socket, owned, grant); }
                    catch (Exception refused) { System.err.println(failureLine(Stage.PEER_CHECK, refused, 0)); socket.close(); continue; }
                    Bundle request = authority(); request.putString("grant_token", grant);
                    Bundle ack = provider.call("ack", request);
                    if (ack == null || ack.keySet().size() != 1 || !ack.containsKey("acknowledged")
                            || !ack.getBoolean("acknowledged")) { connection.stop(); continue; }
                    if (stopping) { connection.stop(); continue; }
                    // ACK closed only the Hub's original; the actor exclusively owns this dup FD.
                    connections.add(connection); final Connection actor = connection;
                    new Thread(() -> {
                        try { actor.run(); }
                        finally { connections.remove(actor); permits.release(); closeFocusWhenIdle(); }
                    }, "inside-window").start();
                    transferred = true; admitted = true;
                } finally {
                    try { if (received != null) received.close(); }
                    finally {
                        if (!transferred) {
                            if (connection != null) connection.stop();
                            else if (owned != null) try { Os.close(owned); } catch (ErrnoException ignored) { }
                            permits.release();
                        }
                    }
                }
            }
        } finally {
            stopping = true;
            for (Connection connection : new HashSet<>(connections)) connection.stop();
            closeFocusWhenIdle();
        }
    }
    /** Last actor still needs the window witness while retiring held input. */
    private synchronized void closeFocusWhenIdle() {
        if (!stopping || !connections.isEmpty() || !unresolved.isEmpty()) return;
        try { focus.close(); focusClosed = true; }
        catch (Exception failure) { cleanupFailure = true; System.err.println(failureLine(Stage.CLEANUP_FOCUS, failure, 0)); }
    }
    private Bundle authority() {
        Bundle value = new Bundle(); value.putString("session", session); value.putInt("app_uid", appUid);
        value.putInt("shell_pid", backend.pid); value.putLong("birth", backend.birth);
        value.putLong("generation", generation); return value;
    }
    /** Same legitimate shell acquisition as Android16 cmd content, without an app ProcessRecord. */
    private final class ExternalProvider implements AutoCloseable {
        private final String authority = "dev.loopy.desktop.inside";
        private final IBinder token = new Binder();
        private final Object manager, provider;
        private final Method remove, call;
        private boolean closed;
        ExternalProvider() throws Exception {
            Class<?> iam = Class.forName("android.app.IActivityManager");
            manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            Method acquire = iam.getMethod("getContentProviderExternal", String.class, int.class,
                IBinder.class, String.class);
            remove = iam.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class);
            call = Class.forName("android.content.IContentProvider").getMethod("call",
                android.content.AttributionSource.class, String.class, String.class, String.class, Bundle.class);
            Object holder = acquire.invoke(manager, authority, 0, token, "*cmd*");
            AndroidInsideDisplay.check(holder != null, "inside-provider-missing");
            Object actual;
            try {
                actual = holder.getClass().getField("provider").get(holder);
                AndroidInsideDisplay.check(actual != null, "inside-provider-missing");
            } catch (Exception failure) { remove.invoke(manager, authority, token, 0); throw failure; }
            provider = actual;
        }
        Bundle call(String method, Bundle extras) throws Exception {
            AndroidInsideDisplay.check(method.equals("take") || method.equals("ack")
                || method.equals("focus") || method.equals("release_focus"), "inside-provider-method");
            return (Bundle) call.invoke(provider, context.getAttributionSource(), authority, method, null, extras);
        }
        @Override public synchronized void close() throws Exception {
            if (closed) return; remove.invoke(manager, authority, token, 0); closed = true;
        }
    }
    private void quarantine(Connection failed) {
        unresolved.add(failed); stopping = true;
        for (Connection connection : new HashSet<>(connections)) connection.stop();
    }
    private final class Connection {
        private final LocalSocket socket;
        private final FileDescriptor fd;
        private final int pid;
        private final long peerBirth;
        private final StructStat fdIdentity;
        private final AndroidInsideBrokerPolicy policy;
        private final AndroidInsideSendGuard send;
        private final AndroidInsidePacketWriter writer;
        private Message reply; private long replySequence = -1; private Frame sentFrame;
        private final String grantToken; private final ExternalProvider focusProvider;
        private final byte[] incoming = new byte[4100];
        private int received, expected = 4;
        private long packetStarted, sequence, frameSequence, closeDeadline, frameDeadline;
        private final long openDeadline;
        private String window;
        private Stage stage = Stage.PEER_CHECK;
        private AndroidInsideDisplay display;
        private AndroidInsideInput input;
        private AndroidInsideTaskGroup.Reservation reservation;
        private boolean fdClosed;
        private boolean retired, taskRemoved, displayRemoved, inputsReleased, focusReleased, compressedFrames;
        private volatile boolean stopped;
        Connection(LocalSocket socket, FileDescriptor owned, String grantToken) throws Exception {
            this.socket = socket; fd = owned; this.grantToken = grantToken;
            AndroidInsideDisplay.check(socket.getFileDescriptor() == fd, "inside-owned-fd");
            Credentials peer = socket.getPeerCredentials();
            AndroidInsideDisplay.check(peer.getUid() == appUid && peer.getPid() > 0, "inside-peer-credentials");
            pid = peer.getPid(); peerBirth = birth(pid, appUid); fdIdentity = Os.fstat(fd);
            openDeadline = SystemClock.elapsedRealtime() + 15000;
            AndroidInsideDisplay.check(OsConstants.S_ISSOCK(fdIdentity.st_mode), "inside-peer-socket");
            Os.fcntlInt(fd, OsConstants.F_SETFL, Os.fcntlInt(fd, OsConstants.F_GETFL, 0) | OsConstants.O_NONBLOCK);
            policy = new AndroidInsideBrokerPolicy(session, generation, appUid, peer.getUid(), pid, peerBirth,
                AndroidInsideInput.keys());
            send = new AndroidInsideSendGuard(SystemClock::elapsedRealtime,
                this::checkTransportPeer, this::checkPeer);
            writer = new AndroidInsidePacketWriter(new AndroidInsidePacketWriter.Sink() {
                @Override public int write(byte[] bytes, int offset, int length) throws IOException {
                    try {
                        send.beforeAttempt(length); int wrote;
                        try { wrote = Os.write(fd, bytes, offset, length); }
                        catch (ErrnoException busy) {
                            if (busy.errno != OsConstants.EAGAIN && busy.errno != OsConstants.EINTR) throw busy;
                            return 0;
                        }
                        AndroidInsideDisplay.check(wrote > 0, "inside-send-eof"); return wrote;
                    } catch (Exception failure) { send.failed(); throw new IOException("inside-send-failed", failure); }
                }
                @Override public void flush() throws IOException { send.endPacket(); }
            }); focusProvider = new ExternalProvider();
        }
        private Bundle focusCall(String method, IBinder token) throws Exception {
            Bundle request = authority(); request.putString("grant_token", grantToken);
            if (token != null) { request.putBinder("window_token", token); focus.addTransactionCodes(request); }
            return focusProvider.call(method, request);
        }
        private boolean windowFocused(IBinder token) throws Exception {
            Bundle result = focusCall("focus", token);
            AndroidInsideDisplay.check(result != null && result.keySet().size() == 1
                && result.get("focused") instanceof Boolean, "inside-focus-service");
            return result.getBoolean("focused");
        }
        void checkPeer() throws Exception {
            checkTransportPeer();
            AndroidInsideDisplay.check(birth(pid, appUid) == peerBirth, "inside-peer-replaced");
        }
        private void checkTransportPeer() throws Exception {
            AndroidInsideDisplay.check(!stopped && !stopping, "inside-connection-stopped");
            StructStat current = Os.fstat(fd); Credentials peer = socket.getPeerCredentials();
            AndroidInsideDisplay.check(current.st_dev == fdIdentity.st_dev && current.st_ino == fdIdentity.st_ino
                && current.st_mode == fdIdentity.st_mode && peer.getUid() == appUid && peer.getPid() == pid,
                "inside-peer-replaced");
        }
        private void poll(int events, int timeout) throws Exception {
            StructPollfd value = new StructPollfd(); value.fd = fd; value.events = (short) events;
            try {
                Os.poll(new StructPollfd[] {value}, timeout);
                AndroidInsideDisplay.check((value.revents & (OsConstants.POLLERR | OsConstants.POLLNVAL)) == 0,
                    "inside-socket-error");
            } catch (Exception failure) { send.failed(); writer.failed(); throw failure; }
        }
        /** Header/body state survives EAGAIN. Truncated or slow packets never restart at a new header. */
        private ClientPacket read() throws Exception {
            while (received < expected) {
                int got;
                try { got = Os.read(fd, incoming, received, expected - received); }
                catch (ErrnoException empty) {
                    if (empty.errno == OsConstants.EINTR) continue;
                    if (empty.errno != OsConstants.EAGAIN) throw empty;
                    AndroidInsideDisplay.check(received == 0 || SystemClock.elapsedRealtime() - packetStarted < 2000,
                        "inside-packet-timeout"); return null;
                }
                AndroidInsideDisplay.check(got > 0, "inside-peer-eof");
                if (received == 0) packetStarted = SystemClock.elapsedRealtime(); received += got;
                if (received == 4 && expected == 4) {
                    int size = ByteBuffer.wrap(incoming, 0, 4).getInt();
                    AndroidInsideDisplay.check(size >= 5 && size <= 4096, "inside-packet-size"); expected = size + 4;
                }
            }
            ClientPacket result = new Reader(new ByteArrayInputStream(incoming, 0, expected)).readClient();
            received = 0; expected = 4; return result;
        }
        void run() {
            try {
                stage = Stage.HELLO;
                checkPeer(); writer.start(Message.hello(session, appUid, backend));
                while (!stopped && !stopping) {
                    stage = Stage.PEER_CHECK;
                    if (writer.pending()) checkTransportPeer(); else checkPeer();
                    AndroidInsideDisplay.check(display != null || SystemClock.elapsedRealtime() < openDeadline,
                        "inside-open-timeout");
                    AndroidInsideDisplay.check(retired || policy.pendingFrame() == null
                        || SystemClock.elapsedRealtime() < frameDeadline, "inside-frame-release-timeout");
                    stage = Stage.CLIENT_READ; ClientPacket packet = read();
                    if (packet != null) handle(packet);
                    if (retired) {
                        stage = Stage.CLOSE_FRAME;
                        if (policy.pendingFrame() == null && !writer.pending() && reply == null)
                            respond(policy.closed(taskRemoved, displayRemoved, inputsReleased));
                        if (policy.pendingFrame() != null)
                            AndroidInsideDisplay.check(SystemClock.elapsedRealtime() < closeDeadline, "inside-close-frame-timeout");
                    }
                    if (!writer.pending() && reply != null) { writer.start(reply); reply = null; }
                    else if (!retired && !writer.pending() && display != null
                            && policy.status() == AndroidInsideBrokerPolicy.Status.ACTIVE) {
                        stage = Stage.CAPTURE;
                        AndroidInsideDisplay.Pixels pixels = display.pixels(policy.pendingFrame() == null);
                        if (pixels != null) {
                            stage = Stage.FRAME_PREPARE;
                            Frame frame = new Frame(display.lease(), pixels.geometry, ++frameSequence,
                                pixels.geometry.width * 4, pixels.bytes.length, AndroidInsideProtocol.RGBA8888);
                            Message outgoing = AndroidInsideFrameDelivery.offer(policy, frame, pixels.bytes,
                                compressedFrames, () -> {
                                    stage = Stage.FRAME_OBSERVE;
                                    TaskObservation actual = display.observe(); checkPeer();
                                    AndroidInsideDisplay.check(pixels.geometry.same(display.geometry()), "inside-frame-resized");
                                    return actual;
                                });
                            if (outgoing != null) {
                                frameDeadline = SystemClock.elapsedRealtime() + 5000;
                                stage = Stage.FRAME_WRITE;
                                writer.start(outgoing);
                            }
                        }
                    }
                    if (writer.sendingFrame()) stage = Stage.FRAME_WRITE;
                    Message completed = writer.burst(SystemClock::elapsedRealtime);
                    if (completed != null) {
                        if (completed.frame != null) sentFrame = completed.frame;
                        else if (completed.type == Type.HELLO) replySequence = 0;
                        else if (completed.type == Type.OPENED || completed.type == Type.ACK) {
                            AndroidInsideProtocol.require(completed.requestSequence == replySequence, "inside-reply-sequence");
                            replySequence = 0;
                        } else if (completed.type == Type.CLOSED) return;
                    }
                    stage = Stage.SOCKET_POLL; poll(OsConstants.POLLIN | (writer.pending() ? OsConstants.POLLOUT : 0), 16);
                }
            } catch (Exception failure) {
                System.err.println(failureLine(stage, failure, sequence));
                policy.failed(); retire();
                try { if (writer.canReportError()) {
                    writer.start(Message.error(sequence, failure instanceof AndroidInsideBrokerPolicy.Rejected
                    ? ((AndroidInsideBrokerPolicy.Rejected) failure).code
                    : failure instanceof AndroidInsideTargetGuard.Refused ? ErrorCode.TARGET_UNAVAILABLE : ErrorCode.HOST_UNAVAILABLE));
                    while (writer.pending()) { writer.step(); if (writer.pending()) poll(OsConstants.POLLOUT, 20); }
                } }
                catch (Exception ignored) { }
            } finally {
                retire(); stop(); writer.abandonAfterDisconnect(); reply = null;
                if (reservation != null) reservation.finish(taskRemoved && displayRemoved && inputsReleased && focusReleased && fdClosed);
                if (focusReleased) try { focusProvider.close(); } catch (Exception failure) { System.err.println(failureLine(Stage.CLEANUP_FOCUS, failure, sequence)); }
                policy.abandonFramesAfterDisconnect();
                if (!taskRemoved || !displayRemoved || !inputsReleased || !focusReleased || !fdClosed) quarantine(this);
                else if (window != null) windows.remove(window);
            }
        }
        private void respond(Message message) throws AndroidInsideBrokerPolicy.Rejected {
            if (reply != null) throw new AndroidInsideBrokerPolicy.Rejected(ErrorCode.OPERATION_PENDING);
            reply = message;
        }
        private void handle(ClientPacket packet) throws Exception {
            stage = Stage.CLIENT_ADMISSION;
            checkPeer();
            if (packet.release != null) {
                stage = Stage.FRAME_RETIREMENT;
                AndroidInsideDisplay.check(sentFrame != null && policy.pendingFrame() == sentFrame, "inside-frame-release");
                AndroidInsideDisplay.check(policy.releaseFrame(packet.release), "inside-frame-release");
                sentFrame = null; frameDeadline = 0; return;
            }
            Command value = packet.command; sequence = value.sequence;
            if (replySequence != 0) throw new AndroidInsideBrokerPolicy.Rejected(ErrorCode.OPERATION_PENDING);
            replySequence = sequence;
            stage = Stage.TARGET_RESOLVE;
            Target resolved = value.action.opens() ? AndroidInsideDisplay.resolve(context, value.target, appUid) : null;
            stage = Stage.TASK_OBSERVE;
            TaskObservation before = display == null || value.action == Action.CLOSE ? null : display.observe();
            stage = Stage.POLICY_ADMISSION;
            policy.accept(value, resolved, before);
            if (value.action.opens()) {
                compressedFrames = value.compact;
                stage = Stage.OPEN_DISPLAY;
                AndroidInsideDisplay.check(windows.add(value.stamp.window), "inside-window-already-open");
                window = value.stamp.window;
                reservation = taskGroup.begin(value.stamp, resolved);
                display = new AndroidInsideDisplay(context, value.stamp, resolved, value.geometry,
                    this::checkPeer, focus, this::windowFocused, appUid, reservation);
                display.create();
                input = new AndroidInsideInput(display);
                stage = Stage.OPEN_LAUNCH; TaskObservation actual = display.launch(value.initialUrl);
                reservation.check(); reservation.publish(display::sharedTask);
                stage = Stage.OPEN_ACK; respond(policy.opened(actual, display.geometry())); return;
            }
            if (value.action == Action.CLOSE) { stage = Stage.CLOSE; retire(); return; }
            boolean released = false;
            if (value.action == Action.RELEASE_ALL || value.action == Action.RESIZE
                    || value.action == Action.FOCUS && !value.pressed) {
                stage = Stage.INPUT_RETIRE;
                released = input.releaseAll(); AndroidInsideDisplay.check(released, "inside-input-cleanup-pending");
            }
            if (value.action == Action.RESIZE) { stage = Stage.RESIZE; display.resize(value.geometry); }
            else if (value.action == Action.FOCUS && value.pressed) { stage = Stage.FOCUS_ON; display.focus(); }
            else if (value.action == Action.FOCUS) stage = Stage.FOCUS_OFF;
            else if (value.action != Action.RELEASE_ALL) { stage = Stage.INPUT_APPLY; input.apply(value); }
            stage = Stage.COMMAND_COMMIT;
            checkPeer(); respond(policy.committed(display.observe(), display.geometry(), released));
        }
        private void retire() {
            if (retired) return; retired = true;
            if (reservation != null) reservation.retire();
            policy.retire(); inputsReleased = input == null || input.retireInputs();
            if (!inputsReleased) System.err.println(failureLine(Stage.CLEANUP_INPUT,
                new AndroidInsideDisplay.FixedFailure("inside-input-retirement-unconfirmed"), sequence));
            taskRemoved = display == null; displayRemoved = display == null;
            if (display != null) {
                try { taskRemoved = display.removeOwnedTask(); } catch (Exception failure) { System.err.println(failureLine(Stage.CLEANUP_TASK, failure, sequence)); }
                try { displayRemoved = display.releaseDisplay(); } catch (Exception failure) { System.err.println(failureLine(Stage.CLEANUP_DISPLAY, failure, sequence)); }
            }
            if (inputsReleased && taskRemoved && displayRemoved) try {
                Bundle result = focusCall("release_focus", null);
                focusReleased = result != null && result.keySet().size() == 1 && Boolean.TRUE.equals(result.get("released"));
                AndroidInsideDisplay.check(focusReleased, "inside-focus-cleanup");
            } catch (Exception failure) { System.err.println(failureLine(Stage.CLEANUP_FOCUS, failure, sequence)); }
            closeDeadline = SystemClock.elapsedRealtime() + 2000;
        }
        synchronized void stop() {
            if (stopped) return;
            stopped = true;
            try { socket.shutdownInput(); } catch (IOException ignored) { }
            try { socket.shutdownOutput(); } catch (IOException ignored) { }
            try { socket.close(); } catch (IOException ignored) { }
            // LocalSocket(FileDescriptor) borrows rather than closes its supplied descriptor.
            try { Os.close(fd); fdClosed = true; } catch (ErrnoException ignored) { }
            if (display == null || focusReleased) try { focusProvider.close(); } catch (Exception ignored) { }
        }
    }
    void supervisedReady(Runnable value) { ready = value; }
    BackendIdentity backend() { return backend; }
    void requestStop() {
        stopping = true;
        for (Connection connection : new HashSet<>(connections)) connection.stop();
    }
    boolean drained() { return connections.isEmpty(); }
    boolean cleanupComplete() {
        closeFocusWhenIdle();
        return stopping && drained() && unresolved.isEmpty() && focusClosed && !cleanupFailure;
    }
    public static void main(String[] args) { AndroidInsideSupervisor.run(args); }
}
