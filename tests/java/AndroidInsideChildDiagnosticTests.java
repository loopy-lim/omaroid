package dev.loopy.desktop;

import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class AndroidInsideChildDiagnosticTests {
    static int checks;
    static final String FIRST="LOOPY_INSIDE_FAILURE stage=CAPTURE reason=inside-focus-service sequence=2\n";
    static AndroidInsideChildDiagnostic.Record failure() {
        return new AndroidInsideChildDiagnostic.Record("CAPTURE","inside-focus-service",2);
    }
    static AndroidInsideChildDiagnostic.Snapshot snapshot(long generation) {
        return new AndroidInsideChildDiagnostic.Snapshot(true,42,99,generation,failure());
    }
    public static void main(String[] args) throws Exception {
        if(args[0].equals("parser"))parser();
        else if(args[0].equals("rpc"))rpc();
        else if(args[0].equals("controller"))controller();
        else if(args[0].equals("service"))service();
        else if(args[0].equals("isolation"))isolation();
        else if(args[0].equals("eof"))eof();
        else throw new AssertionError("unknown test case");
        System.out.println("checks="+checks);
    }
    static void feed(AndroidInsideChildDiagnostic.Scanner s,String value) {
        byte[] raw=value.getBytes(StandardCharsets.US_ASCII);s.accept(raw,0,raw.length);
    }
    static void parser() throws Exception {
        AndroidInsideChildDiagnostic.Scanner s=new AndroidInsideChildDiagnostic.Scanner();
        feed(s,"private account URL /tmp/path\n");
        feed(s,"LOOPY_INSIDE_FAILURE stage=CAPTURE reason=private-message sequence=2\n");
        byte[] oversized=new byte[4096];Arrays.fill(oversized,(byte)'x');s.accept(oversized,0,oversized.length);
        feed(s,FIRST);check(s.first()==null,"overflow tail was interpreted as a new line");feed(s,"\n");
        byte[] first=FIRST.getBytes(StandardCharsets.US_ASCII);
        for(byte b:first)s.accept(new byte[]{b},0,1);
        check(s.first()!=null&&s.first().stage.equals("CAPTURE")&&s.first().reason.equals("inside-focus-service")
            &&s.first().sequence==2,"fragmented fixed failure was lost");
        feed(s,"LOOPY_INSIDE_FAILURE stage=CLEANUP_TASK reason=inside-task-gone sequence=3\n");
        check(s.first().sequence==2&&s.first().stage.equals("CAPTURE"),"cleanup overwrote first failure");
        check(new AndroidInsideChildDiagnostic.Scanner().first()==null,"failure crossed child collectors");
        for(String bad:new String[]{"-1","01","9223372036854775808","2 extra","+2",""}) {
            AndroidInsideChildDiagnostic.Scanner n=new AndroidInsideChildDiagnostic.Scanner();
            feed(n,"LOOPY_INSIDE_FAILURE stage=CAPTURE reason=inside-focus-service sequence="+bad+"\n");
            check(n.first()==null,"noncanonical sequence admitted");
        }
        for(String row:new String[]{FIRST.replace("CAPTURE","UNKNOWN"),FIRST.replace("inside-focus-service","inside-arbitrary"),
                FIRST.replace("inside-focus-service","policy-NOT_A_CODE"),FIRST.replace("inside-focus-service","target-NOT_A_REASON"),
                FIRST.replace("\n","\r\n"),FIRST.replace("sequence=2","sequence=2 token=private")}) {
            AndroidInsideChildDiagnostic.Scanner n=new AndroidInsideChildDiagnostic.Scanner();feed(n,row);
            check(n.first()==null,"unknown diagnostic fields admitted");
        }
        AndroidInsideChildDiagnostic.Scanner typed=new AndroidInsideChildDiagnostic.Scanner();
        feed(typed,"LOOPY_INSIDE_FAILURE stage=PEER_CHECK reason=inside-frame-release-timeout sequence=0\n");
        check(typed.first()!=null&&typed.first().sequence==0,"fixed timeout was lost");
        reject(()->new AndroidInsideChildDiagnostic.Record("CAPTURE","private",1));
        reject(()->new AndroidInsideChildDiagnostic.Snapshot(false,42,99,71,failure()));
        check(snapshot(71).matches(42,99,71)&&!snapshot(71).matches(42,100,71)
            &&!snapshot(71).matches(43,99,71)&&!snapshot(71).matches(42,99,72),"snapshot lifetime fence missing");
    }
    static final class Remote implements IBinder {
        long generation=71; boolean supported=true,extra,invalid; int calls,stopCalls;
        @Override public boolean transact(int code,Parcel data,Parcel reply,int flags) throws RemoteException {
            data.enforceInterface(AndroidInsideHostRpc.DESCRIPTOR);
            check(data.readLong()==71&&data.dataAvail()==0&&flags==0,"request contains extra fields");
            if(code==3){stopCalls++;reply.writeNoException();new AndroidInsideHostRpc.Reply("CLEANUP_PENDING",42,99,71,false).write(reply);return true;}
            calls++;check(code==4,"diagnostic changed legacy transaction");
            if(!supported)return false;
            reply.writeNoException();reply.writeInt(invalid?2:1);reply.writeInt(42);reply.writeLong(99);
            reply.writeLong(generation);reply.writeInt(1);reply.writeString("CAPTURE");
            reply.writeString("inside-focus-service");reply.writeLong(2);if(extra)reply.writeInt(7);return true;
        }
    }
    static void rpc() throws Exception {
        Remote remote=new Remote();AndroidInsideHostRpc.Client client=new AndroidInsideHostRpc.Client(remote);
        check(client.diagnostics(71).matches(42,99,71),"typed diagnostic lifetime changed");
        remote.extra=true;reject(()->client.diagnostics(71));remote.extra=false;
        remote.generation=72;reject(()->client.diagnostics(71));remote.generation=71;
        remote.invalid=true;reject(()->client.diagnostics(71));remote.invalid=false;
        remote.supported=false;reject(()->client.diagnostics(71));
        check(remote.calls==5,"old server triggered a second RPC fallback");
        Parcel old=Parcel.obtain();new AndroidInsideHostRpc.Reply("READY",42,99,71,false).write(old);
        check(old.readString().equals("READY")&&old.readInt()==42&&old.readLong()==99
            &&old.readLong()==71&&old.readInt()==0&&old.dataAvail()==0,"legacy Reply bytes changed");
    }
    static void controller() throws Exception {
        Remote remote=new Remote();DiagnosticController c=new DiagnosticController(new AndroidInsideHostRpc.Client(remote));
        check(c.canDiagnose(),"ready manual query unavailable");c.diagnose();
        check(c.worker.jobs.size()+c.diagnosticWorker.jobs.size()==1&&remote.calls==0&&c.model.state()==DiagnosticController.State.RUNNING,
            "manual query ran synchronously or mutated lifecycle");
        diagnosticQueue(c).runOne();check(c.diagnostic()==null,"worker published before main generation fence");c.main.runOne();
        check(c.diagnostic()!=null&&c.diagnostic().failure.sequence==2&&c.model.generation()==71
            &&c.model.state()==DiagnosticController.State.RUNNING,"valid manual result was lost");
        c.diagnose();diagnosticQueue(c).runOne();c.client=new AndroidInsideHostRpc.Client(new Remote());c.main.runOne();
        check(c.diagnostic()==null&&c.diagnosticStatus().isEmpty(),"old Binder diagnostic remained visible");
        Remote r2=new Remote();DiagnosticController stale=new DiagnosticController(new AndroidInsideHostRpc.Client(r2));
        stale.diagnose();diagnosticQueue(stale).runOne();long t=stale.model.attempt();stale.model.observe(t,71,"STOPPED",0,0,true);
        stale.main.runOne();check(stale.diagnostic()==null&&stale.model.generation()==0,"old generation callback applied");
        DiagnosticController busy=new DiagnosticController(new AndroidInsideHostRpc.Client(new Remote()));busy.rpcBusy=true;
        busy.diagnose();check(busy.worker.jobs.isEmpty()&&busy.diagnosticWorker.jobs.isEmpty()&&busy.model.state()==DiagnosticController.State.RUNNING,
            "manual diagnostics overlapped lifecycle RPC");
    }
    static DiagnosticController.Queue diagnosticQueue(DiagnosticController c){
        return c.worker.jobs.isEmpty()?c.diagnosticWorker:c.worker;
    }
    static void isolation() throws Exception {
        Remote remote=new Remote();DiagnosticController c=new DiagnosticController(new AndroidInsideHostRpc.Client(remote));
        DiagnosticController.AndroidInsideAppHub.quiesces=0;c.diagnose();
        DiagnosticController.Queue blocked=diagnosticQueue(c);blocked.holdOne();
        check(c.main.delays.get(0)==2000,"diagnostic deadline was not independent");c.main.runTimer();
        check(c.diagnosticStatus().equals("DIAGNOSTIC_TIMEOUT")&&c.model.state()==DiagnosticController.State.RUNNING
            &&DiagnosticController.AndroidInsideAppHub.quiesces==0,"diagnostic timeout changed lifecycle or Hub");
        c.diagnose();check(blocked.jobs.isEmpty()&&blocked.held!=null,"timed-out held query admitted another job");
        c.stop(clean->{throw new AssertionError("unproven clean ACK");});c.worker.runOne();
        check(remote.stopCalls==1,"stalled diagnostic blocked the independent same-generation STOP");c.main.runOne();
        check(c.model.state()==DiagnosticController.State.STOPPING&&c.model.generation()==71
            &&DiagnosticController.AndroidInsideAppHub.quiesces==1,"diagnostic induced cleanup failure");
    }
    static void service() throws Exception {
        DiagnosticService s=new DiagnosticService();s.scope=new DiagnosticService.Scope();s.scope.child.value=snapshot(71);
        DiagnosticService.Caller own=new DiagnosticService.Caller(10330,500,600);
        check(s.query(own,71).matches(42,99,71),"exact caller diagnostic refused");int reads=s.scope.child.reads;
        for(DiagnosticService.Caller foreign:new DiagnosticService.Caller[]{new DiagnosticService.Caller(10331,500,600),
                new DiagnosticService.Caller(10330,501,600),new DiagnosticService.Caller(10330,500,601)})
            check(!s.query(foreign,71).available,"foreign caller diagnostic escaped");
        check(!s.query(own,72).available&&s.scope.child.reads==reads,"stale scope was read");
        s.scope=null;check(!s.query(own,71).available,"absent scope fabricated failure");
    }
    static void finish(AndroidInsideChildDiagnostic.Scanner scanner) throws Exception {
        try { scanner.getClass().getMethod("finish").invoke(scanner); }
        catch(NoSuchMethodException absent){throw new AssertionError("partial native stderr was not discarded at EOF",absent);}
    }
    static void eof() throws Exception {
        AndroidInsideChildDiagnostic.Scanner partial=new AndroidInsideChildDiagnostic.Scanner();
        feed(partial,FIRST.substring(0,FIRST.length()-2));finish(partial);feed(partial,"2\n");
        check(partial.first()==null,"unterminated stderr survived EOF and formed a failure");
        AndroidInsideChildDiagnostic.Scanner complete=new AndroidInsideChildDiagnostic.Scanner();
        feed(complete,FIRST);finish(complete);
        check(complete.first()!=null&&complete.first().sequence==2,"EOF erased the typed first failure");
    }
    interface Throwing {void run() throws Exception;}
    static void reject(Throwing f) throws Exception {try{f.run();throw new AssertionError("invalid accepted");}
        catch(IllegalArgumentException|RemoteException expected){checks++;}}
    static void check(boolean ok,String why){checks++;if(!ok)throw new AssertionError(why);}
}
