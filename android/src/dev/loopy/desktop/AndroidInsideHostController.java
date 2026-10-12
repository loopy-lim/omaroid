package dev.loopy.desktop;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import java.io.IOException;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import rikka.shizuku.Shizuku;

/** Service-owned shell backend. Binder availability is separate from a live, ready child. */
public final class AndroidInsideHostController implements AutoCloseable {
    // BEGIN PURE POLICY
    public enum State { IDLE, NOT_INSTALLED, SERVER_STOPPED, ACCESS_REQUIRED, UNSUPPORTED_UID,
        BINDING, STARTING, RUNNING, STOPPING, CLEANUP_FAILED, ERROR, CLOSED }
    public static final class Model {
        private State state=State.IDLE;
        private String session="";
        private long attempt, generation, birth;
        private int pid;
        private boolean closed, paused;
        public State state() { return state; }
        public String session() { return session; }
        public long attempt() { return attempt; }
        public long generation() { return generation; }
        public int pid() { return pid; }
        public long birth() { return birth; }
        public boolean paused() { return paused; }
        public long refresh(String token, boolean installed, boolean alive, boolean granted, int uid) {
            String wanted=token!=null && token.matches("[A-Za-z0-9-]{1,64}")?token:"";
            if (closed) return 0;
            if (generation>0) {
                if (!session.equals(wanted)) state=State.STOPPING;
                else if (!alive || !granted || uid!=2000) state=State.CLEANUP_FAILED;
                return 0;
            }
            if (!session.equals(wanted)) { attempt++; state=State.IDLE; session=wanted;paused=false; }
            if (wanted.isEmpty()) { state=State.IDLE; return 0; }
            if (!installed) { state=State.NOT_INSTALLED; return 0; }
            if (!alive) { state=State.SERVER_STOPPED; return 0; }
            if (uid!=2000) { state=State.UNSUPPORTED_UID; return 0; }
            if (!granted) { state=State.ACCESS_REQUIRED; return 0; }
            if (paused) return 0;
            if (state==State.BINDING || state==State.ERROR) return 0;
            state=State.BINDING;
            if (++attempt<=0) { state=State.ERROR; return 0; }
            return attempt;
        }
        public void retry() { if (!closed && generation==0) { paused=false;if(state==State.ERROR)state=State.IDLE; } }
        public boolean bound(long ticket, long value) {
            if (closed || state!=State.BINDING || ticket!=attempt || value<=0) return false;
            generation=value; state=State.STARTING; return true;
        }
        public boolean observe(long ticket, long value, String reply, int child, long born, boolean cleanup) {
            if (ticket!=attempt || value<=0 || value!=generation) return false;
            if ("STOPPED".equals(reply)) {
                if (!cleanup) { state=State.CLEANUP_FAILED; return false; }
                generation=0;pid=0;birth=0;state=closed?State.CLOSED:State.IDLE;return true;
            }
            if ("CLEANUP_PENDING".equals(reply) || "STOPPING".equals(reply)) { state=State.STOPPING;return true; }
            if ("REFUSED".equals(reply)) {
                if (cleanup) {
                    if (pid!=0 || child!=0 || born!=0) return false;
                    generation=0;paused=true;state=closed?State.CLOSED:State.ERROR;return true;
                }
                state=State.CLEANUP_FAILED;return true;
            }
            if (closed || state==State.STOPPING || state==State.CLEANUP_FAILED) return false;
            if ("STARTING".equals(reply)) return state==State.STARTING && !cleanup;
            if (!"READY".equals(reply) || cleanup || child<=0 || born<=0
                    || (pid!=0 && (pid!=child || birth!=born))) return false;
            pid=child;birth=born;state=State.RUNNING;return true;
        }
        public boolean requestStop() {
            paused=true;
            if (generation>0) { state=State.STOPPING;return true; }
            attempt++;state=closed?State.CLOSED:State.IDLE;return false;
        }
        public void died(long ticket) { if (ticket==attempt) state=generation>0?State.CLEANUP_FAILED:State.ERROR; }
        public void failed(long ticket) { died(ticket); }
        public boolean expire(long ticket, long value, long now, long deadline) {
            if (ticket!=attempt || value!=generation || now<0 || deadline<=0 || now<deadline
                    || (value==0 && state!=State.BINDING)) return false;
            failed(ticket); return true;
        }
        public void close() { closed=true;requestStop(); }
    }
    // END PURE POLICY
    private static final int PERMISSION_REQUEST=24110;
    private static final AtomicLong GENERATIONS=new AtomicLong();
    private final Context context;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService diagnosticWorker=Executors.newSingleThreadExecutor(work-> {
        Thread thread=new Thread(work,"inside-diagnostic");thread.setDaemon(true);return thread;
    });
    private final Model model=new Model();
    private final IBinder owner=new Binder();
    private final ArrayList<Consumer<Boolean>> stops=new ArrayList<>();
    private String wanted="", hubToken="", failure="";
    private ServiceConnection connection;
    private Shizuku.UserServiceArgs arguments;
    private AndroidInsideHostRpc.Client client;
    private boolean closed, rpcBusy, stopIssued;
    private long startDeadline, stopDeadline;
    private long rpcSerial;
    private boolean diagnoseBusy;
    private long diagnosticSerial, diagnosticTicket, diagnosticGeneration;
    private AndroidInsideHostRpc.Client diagnosticClient;
    private AndroidInsideChildDiagnostic.Snapshot diagnostic;
    private String diagnosticStatus="";
    private final Shizuku.OnBinderReceivedListener received=()->main.post(this::refresh);
    private final Shizuku.OnBinderDeadListener dead=()->main.post(()->lost(model.attempt()));
    private final Shizuku.OnRequestPermissionResultListener permission=(request,result)-> {
        if (request==PERMISSION_REQUEST) main.post(()-> { failure=result==PackageManager.PERMISSION_GRANTED?"":"ACCESS_DENIED";model.retry();refresh(); });
    };
    public AndroidInsideHostController(Context value) {
        context=value.getApplicationContext();
        Shizuku.addBinderReceivedListenerSticky(received);
        Shizuku.addBinderDeadListener(dead);
        Shizuku.addRequestPermissionResultListener(permission);
    }
    public State state() { return model.state(); }
    public String currentSession() { return model.session(); }
    public String failure() { return failure; }
    public boolean canDiagnose() {
        return !closed && !rpcBusy && !diagnoseBusy && client!=null
            && model.generation()>0 && model.pid()>0 && model.birth()>0;
    }
    public AndroidInsideChildDiagnostic.Snapshot diagnostic() {
        return diagnosticClient==client && diagnosticTicket==model.attempt()
            && diagnosticGeneration==model.generation() && diagnostic!=null
            && diagnostic.matches(model.pid(),model.birth(),model.generation()) ? diagnostic : null;
    }
    public String diagnosticStatus() {
        return diagnosticClient==client && diagnosticTicket==model.attempt()
            && diagnosticGeneration==model.generation() ? diagnosticStatus : "";
    }
    /** Explicit read-only request only. Its reply cannot update the lifecycle model or Hub. */
    public void diagnose() {
        if (diagnoseBusy) return;
        diagnostic=null;diagnosticClient=client;diagnosticTicket=model.attempt();
        diagnosticGeneration=model.generation();
        if (!canDiagnose()) { diagnosticStatus="DIAGNOSTIC_UNAVAILABLE";return; }
        final long ticket=model.attempt(), generation=model.generation(), birth=model.birth();
        final int pid=model.pid();final AndroidInsideHostRpc.Client rpc=client;
        final long serial=++diagnosticSerial;
        diagnoseBusy=true;diagnosticStatus="PENDING";
        main.postDelayed(()-> {
            if (diagnoseBusy && diagnosticSerial==serial && client==rpc && ticket==model.attempt()
                    && generation==model.generation()) diagnosticStatus="DIAGNOSTIC_TIMEOUT";
        },2000);
        diagnosticWorker.execute(()-> {
            AndroidInsideChildDiagnostic.Snapshot reply=null;
            try { reply=rpc.diagnostics(generation); }
            catch (Exception unavailable) { /* No ordinary Binder error messages are retained. */ }
            final AndroidInsideChildDiagnostic.Snapshot result=reply;
            main.post(()-> {
                if (diagnosticSerial!=serial) return;
                diagnoseBusy=false;
                if (closed || client!=rpc || ticket!=model.attempt() || generation!=model.generation()
                        || pid!=model.pid() || birth!=model.birth() || "DIAGNOSTIC_TIMEOUT".equals(diagnosticStatus)) return;
                if (result==null || !result.matches(pid,birth,generation)) {
                    diagnosticStatus="DIAGNOSTIC_UNAVAILABLE";return;
                }
                diagnostic=result;diagnosticStatus=result.failure==null?"NO_FAILURE":"AVAILABLE";
            });
        });
    }
    public boolean installed() {
        try { context.getPackageManager().getPackageInfo("moe.shizuku.privileged.api",0);return true; }
        catch (PackageManager.NameNotFoundException missing) { return false; }
    }
    private boolean alive() { return Shizuku.pingBinder(); }
    private int uid() { try { return alive()?Shizuku.getUid():-1; } catch (RuntimeException unavailable) { return -1; } }
    private boolean granted() {
        try { return alive() && Shizuku.checkSelfPermission()==PackageManager.PERMISSION_GRANTED; }
        catch (RuntimeException unavailable) { return false; }
    }
    public void reconcile(String session) {
        if (closed) return;
        wanted=session!=null && session.matches("[A-Za-z0-9-]{1,64}")?session:"";refresh();
    }
    public void refresh() {
        if (closed) return;
        boolean server=alive(), access=server && granted();int serverUid=server?uid():-1;
        long ticket=model.refresh(wanted,installed(),server,access,serverUid);
        if (model.generation()>0) {
            if (!server || !access || serverUid!=2000) {
                AndroidInsideAppHub.quiesce(model.session());
                if (client!=null) { model.requestStop();beginStop(); }
                else failed(model.attempt(),"CLEANUP_UNKNOWN");
            } else if (model.state()==State.STOPPING) beginStop();
            return;
        }
        if (model.paused()) return;
        if (!hubToken.equals(wanted)) {
            unbind(false);
            try { AndroidInsideAppHub.active(context,wanted.isEmpty()?null:wanted);hubToken=wanted; }
            catch (IOException unavailable) { failure="HUB_UNAVAILABLE";model.failed(model.attempt());return; }
        }
        if (ticket>0) { unbind(false);bind(ticket); }
    }
    /** Only a native explicit action can ask for access; refresh never prompts. */
    public void requestAccess() {
        if (closed || !installed() || !alive() || uid()!=2000 || granted()) { refresh();return; }
        try { Shizuku.requestPermission(PERMISSION_REQUEST); }
        catch (RuntimeException unavailable) { failure="ACCESS_REQUEST_FAILED"; }
    }
    public void start() { if (!closed) { model.retry();failure="";refresh(); } }
    private void bind(long ticket) {
        arguments=new Shizuku.UserServiceArgs(new ComponentName(context,AndroidInsideUserService.class))
            .processNameSuffix("inside").daemon(false).tag("loopy-inside-user0").version(AndroidInsideBuild.VERSION);
        final Shizuku.UserServiceArgs args=arguments;
        connection=new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name,IBinder binder) {
                main.post(()-> {
                    if (connection!=this || closed || model.attempt()!=ticket || model.state()!=State.BINDING) return;
                    if (!granted() || uid()!=2000 || binder==null || !binder.isBinderAlive()) { lost(ticket);return; }
                    long generation=GENERATIONS.updateAndGet(old->Math.max(old+1,SystemClock.elapsedRealtimeNanos()));
                    if (!model.bound(ticket,generation)) return;
                    client=new AndroidInsideHostRpc.Client(binder);stopIssued=false;
                    startDeadline=SystemClock.elapsedRealtime()+10000;invoke(true,false);
                });
            }
            @Override public void onServiceDisconnected(ComponentName name) { main.post(()-> { if (connection==this) lost(ticket); }); }
            @Override public void onBindingDied(ComponentName name) { onServiceDisconnected(name); }
            @Override public void onNullBinding(ComponentName name) { onServiceDisconnected(name); }
        };
        final ServiceConnection pending=connection;
        watchDeadline(ticket,0,SystemClock.elapsedRealtime()+10000,"BIND_TIMEOUT",
            ()->connection==pending && model.state()==State.BINDING);
        try { Shizuku.bindUserService(args,connection); }
        catch (RuntimeException unavailable) { failure="BIND_FAILED";model.failed(ticket);unbind(false); }
    }
    private void lost(long ticket) {
        if (ticket!=model.attempt() || closed && model.generation()==0) return;
        model.died(ticket);client=null;failure=model.generation()>0?"CLEANUP_UNKNOWN":"SERVER_UNAVAILABLE";
        if (model.generation()>0) AndroidInsideAppHub.quiesce(model.session());
        finishStops(false);
    }
    private void unbind(boolean destroy) {
        if (connection!=null) {
            try { Shizuku.unbindUserService(arguments,connection,destroy); }
            catch (RuntimeException unavailable) { /* A failed unbind is never cleanup proof. */ }
        }
        connection=null;client=null;arguments=null;
    }
    public void stop(Consumer<Boolean> completed) {
        if (stops.size()>=16) { completed.accept(false);return; }
        if (!rpcBusy) stopIssued=false;
        stops.add(completed);model.requestStop();stopDeadline=0;beginStop();
    }
    private void beginStop() {
        if (!hubToken.isEmpty()) AndroidInsideAppHub.quiesce(hubToken);
        if (model.generation()==0) { retireHub();return; }
        if (stopDeadline==0) {
            stopDeadline=SystemClock.elapsedRealtime()+10000;
            watchDeadline(model.attempt(),model.generation(),stopDeadline,"CLEANUP_TIMEOUT",
                ()->model.state()==State.STOPPING);
        }
        if (client==null) { failure="CLEANUP_UNKNOWN";model.failed(model.attempt());finishStops(false);return; }
        invoke(false,!stopIssued);
    }
    private void retireHub() {
        try { AndroidInsideAppHub.active(context,null);hubToken="";unbind(true);finishStops(true); }
        catch (IOException unavailable) { failure="HUB_RETIRE_FAILED";finishStops(false); }
        stopDeadline=0;
        if (closed && model.generation()==0) worker.shutdown();
        else if (!wanted.isEmpty()) main.post(this::refresh);
    }
    private void invoke(boolean start,boolean stop) {
        if (rpcBusy || client==null || model.generation()==0) return;
        final long ticket=model.attempt(), generation=model.generation();
        final AndroidInsideHostRpc.Client rpc=client;final String session=model.session();
        rpcBusy=true;if (stop) stopIssued=true;
        final long serial=++rpcSerial;
        watchDeadline(ticket,generation,SystemClock.elapsedRealtime()+10000,
            start?"START_TIMEOUT":stop?"CLEANUP_TIMEOUT":"RPC_TIMEOUT",
            ()->rpcBusy && rpcSerial==serial);
        worker.execute(()-> {
            AndroidInsideHostRpc.Reply reply=null;
            try {
                if (start) reply=rpc.start(session,Process.myUid(),Process.myPid(),
                    AndroidInsideShell.birth(Process.myPid(),Process.myUid()),context.getApplicationInfo().sourceDir,
                    AndroidInsideBuild.ID,generation,owner);
                else reply=stop?rpc.stop(generation):rpc.status(generation);
            } catch (Exception unavailable) { /* Only the fixed state is exposed; no remote log/content. */ }
            final AndroidInsideHostRpc.Reply result=reply;
            main.post(()-> {
                rpcBusy=false;
                if (ticket!=model.attempt() || generation!=model.generation()) return;
                if (result==null || result.generation!=generation) { failed(ticket,"RPC_UNAVAILABLE");return; }
                if ("STOPPED".equals(result.state) && result.cleanup) {
                    // Close the Hub only after the service has proven child retirement/reaping.
                    try { AndroidInsideAppHub.active(context,null);hubToken=""; }
                    catch (IOException unavailable) { failed(ticket,"HUB_RETIRE_FAILED");return; }
                }
                boolean accepted=model.observe(ticket,generation,result.state,result.pid,result.birth,result.cleanup);
                if ("REFUSED".equals(result.state)) { failure="START_REFUSED";if(model.generation()>0)model.requestStop(); }
                if (model.generation()==0) { retireHub();return; }
                if (!accepted && model.state()!=State.STOPPING) { failed(ticket,"INVALID_CHILD_REPLY");return; }
                schedule(ticket,generation);
            });
        });
    }
    /** Main-thread timer stays live even if the Binder worker never returns. */
    private void watchDeadline(long ticket,long generation,long deadline,String reason,
            java.util.function.BooleanSupplier pending) {
        main.postDelayed(()-> {
            if (pending.getAsBoolean() && model.expire(ticket,generation,SystemClock.elapsedRealtime(),deadline)) {
                failed(ticket,reason);
                if (generation==0) unbind(false);
            }
        },Math.max(1,deadline-SystemClock.elapsedRealtime()));
    }
    private void schedule(long ticket,long generation) {
        main.postDelayed(()-> {
            if (model.attempt()!=ticket || model.generation()!=generation) return;
            if (model.state()==State.STARTING && SystemClock.elapsedRealtime()>=startDeadline) {
                failure="START_TIMEOUT";model.requestStop();
            }
            if (model.state()==State.STOPPING) {
                if (stopDeadline==0) stopDeadline=SystemClock.elapsedRealtime()+10000;
                if (SystemClock.elapsedRealtime()>=stopDeadline) { failed(ticket,"CLEANUP_TIMEOUT");return; }
                beginStop();
            } else if (model.state()==State.RUNNING || model.state()==State.STARTING) invoke(false,false);
        },model.state()==State.RUNNING?750:150);
    }
    private void finishStops(boolean clean) {
        ArrayList<Consumer<Boolean>> callbacks=new ArrayList<>(stops);stops.clear();
        for (Consumer<Boolean> callback:callbacks) callback.accept(clean);
    }
    private void failed(long ticket,String code) {
        failure=code;model.failed(ticket);
        if(model.generation()>0)AndroidInsideAppHub.quiesce(model.session());
        finishStops(false);
    }
    @Override public void close() {
        if (closed) return;closed=true;
        diagnosticWorker.shutdown();
        Shizuku.removeBinderReceivedListener(received);Shizuku.removeBinderDeadListener(dead);
        Shizuku.removeRequestPermissionResultListener(permission);
        model.close();beginStop();
    }
}
