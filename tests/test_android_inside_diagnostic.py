"""Real parser/RPC and extracted real controller/service adapter bodies.

Boundary doubles do not prove Android Binder, stderr timing or physical cleanup.
Root runs this harness; source agents never execute it.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
JAVA = ROOT / 'android/src/dev/loopy/desktop'


def method(source, signature):
    if source.count(signature) != 1:
        raise AssertionError('missing or ambiguous diagnostic adapter: ' + signature)
    start = source.index(signature); at = source.index('{', start); end = at + 1; depth = 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth:
        raise AssertionError('unterminated diagnostic adapter')
    return source[start:end]


STUBS = {
    'android/os/RemoteException.java': '''package android.os;
public class RemoteException extends Exception { public RemoteException(String s){super(s);} }
''',
    'android/os/IBinder.java': '''package android.os;
public interface IBinder { boolean transact(int code,Parcel data,Parcel reply,int flags) throws RemoteException; }
''',
    'android/os/Parcel.java': '''package android.os;
import java.util.ArrayList;
public final class Parcel {
 final ArrayList<Object> values=new ArrayList<>(); int at;
 public static Parcel obtain(){return new Parcel();} public void recycle(){}
 public void writeInterfaceToken(String s){writeString(s);}
 public void enforceInterface(String s){if(!s.equals(readString()))throw new SecurityException();}
 public void writeString(String s){values.add(s);} public String readString(){return (String)values.get(at++);}
 public void writeInt(int v){values.add(v);} public int readInt(){return (Integer)values.get(at++);}
 public void writeLong(long v){values.add(v);} public long readLong(){return (Long)values.get(at++);}
 public void writeStrongBinder(IBinder v){values.add(v);} public IBinder readStrongBinder(){return (IBinder)values.get(at++);}
 public void writeNoException(){writeInt(0);} public void readException(){if(readInt()!=0)throw new SecurityException();}
 public int dataAvail(){return (values.size()-at)*4;}
}
''',
}

CONTROLLER = r'''
package dev.loopy.desktop;
import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;
final class DiagnosticController {
 POLICY
 static final class Queue {
  final ArrayList<Runnable> jobs=new ArrayList<>();
  final ArrayList<Runnable> timers=new ArrayList<>();final ArrayList<Long> delays=new ArrayList<>();Runnable held;
  void execute(Runnable r){jobs.add(r);} void post(Runnable r){jobs.add(r);}
  void postDelayed(Runnable r,long ms){timers.add(r);delays.add(ms);}
  void runOne(){if(held!=null)return;if(jobs.isEmpty())throw new AssertionError("no queued work");jobs.remove(0).run();}
  void holdOne(){if(held!=null||jobs.isEmpty())throw new AssertionError("missing pending query");held=jobs.remove(0);}
  void runTimer(){if(timers.isEmpty())throw new AssertionError("no timer");delays.remove(0);timers.remove(0).run();}
 }
 static final class SystemClock {static long elapsedRealtime(){return 100;}}
 static final class Process {static int myUid(){return 10330;}static int myPid(){return 500;}}
 static final class Context {static final class Info {String sourceDir="/data/app/fixed/base.apk";}
  Info getApplicationInfo(){return new Info();}}
 static final class AndroidInsideBuild {static final String ID="fixed";}
 static final class AndroidInsideShell {static long birth(int p,int u){return 600;}}
 static final class AndroidInsideAppHub {static int quiesces;
  static void quiesce(String s){quiesces++;}static void active(Context c,String s)throws java.io.IOException{}}
 final Queue main=new Queue(),worker=new Queue(),diagnosticWorker=new Queue(); final Model model=new Model();
 final Context context=new Context();final android.os.IBinder owner=null;
 final ArrayList<java.util.function.Consumer<Boolean>> stops=new ArrayList<>();
 String hubToken="public-session",failure="";boolean stopIssued;long startDeadline,stopDeadline,rpcSerial;
 AndroidInsideHostRpc.Client client; boolean closed,rpcBusy,diagnoseBusy;
 long diagnosticSerial,diagnosticTicket,diagnosticGeneration;
 AndroidInsideHostRpc.Client diagnosticClient;
 AndroidInsideChildDiagnostic.Snapshot diagnostic;
 String diagnosticStatus="";
 DiagnosticController(AndroidInsideHostRpc.Client c){
  client=c;long t=model.refresh("public-session",true,true,true,2000);
  if(!model.bound(t,71)||!model.observe(t,71,"READY",42,99,false))throw new AssertionError();
 }
 void retireHub(){throw new AssertionError("unexpected cleanup retirement");}
 void unbind(boolean destroy){throw new AssertionError("unexpected unbind");}
 METHODS
}
'''

SERVICE = r'''
package dev.loopy.desktop;
final class DiagnosticService {
 final Object lock=new Object(); Scope scope;
 AndroidInsideChildDiagnostic.Snapshot query(Caller c,long g){return diagnostics(c,g);}
 static final class Caller { final int uid,pid; final long birth;
  Caller(int u,int p,long b){uid=u;pid=p;birth=b;}
 }
 static final class Child {
  AndroidInsideChildDiagnostic.Snapshot value; int reads;
  AndroidInsideChildDiagnostic.Snapshot diagnostics(){reads++;return value;}
 }
 static final class Scope {
  long generation=71; int appUid=10330,appPid=500;long appBirth=600; final Child child=new Child();
  boolean caller(Caller c){return c.uid==appUid&&c.pid==appPid&&c.birth==appBirth;}
 }
 METHODS
}
'''


class DiagnosticTests(unittest.TestCase):
    def run_case(self, case):
        self.assertTrue((JAVA / 'AndroidInsideChildDiagnostic.java').exists(),
                        'bounded native failure collector is not implemented')
        controller = (JAVA / 'AndroidInsideHostController.java').read_text()
        self.assertIn('public void diagnose()', controller, 'manual diagnostic query is not implemented')
        policy = controller.split('// BEGIN PURE POLICY\n', 1)[1].split('// END PURE POLICY', 1)[0]
        cm = '\n'.join(method(controller, s) for s in (
            'public boolean canDiagnose()', 'public void diagnose()',
            'public AndroidInsideChildDiagnostic.Snapshot diagnostic()', 'public String diagnosticStatus()',
            'public void stop(Consumer<Boolean> completed)', 'private void beginStop()',
            'private void invoke(boolean start,boolean stop)', 'private void schedule(long ticket,long generation)',
            'private void finishStops(boolean clean)', 'private void failed(long ticket,String code)',
            'private void watchDeadline(long ticket,long generation,long deadline,String reason,'))
        service = (JAVA / 'AndroidInsideUserService.java').read_text()
        sm = method(service, 'private AndroidInsideChildDiagnostic.Snapshot diagnostics(Caller caller, long generation)')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory); files = []
            for name, text in STUBS.items():
                p = root / name; p.parent.mkdir(parents=True, exist_ok=True); p.write_text(text); files.append(p)
            for name, text in (('DiagnosticController.java', CONTROLLER.replace(' POLICY', policy).replace(' METHODS', cm)),
                               ('DiagnosticService.java', SERVICE.replace(' METHODS', sm))):
                p = root / name; p.write_text(text); files.append(p)
            files += [JAVA / 'AndroidInsideChildDiagnostic.java', JAVA / 'AndroidInsideHostRpc.java',
                      ROOT / 'tests/java/AndroidInsideChildDiagnosticTests.java']
            compiled = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', directory, *map(str, files)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run([str(JDK / 'java'), '-cp', directory,
                                     'dev.loopy.desktop.AndroidInsideChildDiagnosticTests', case],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_fragmented_fixed_failure_retains_only_first_and_discards_private_noise(self): self.run_case('parser')
    def test_separate_rpc_exact_fields_generation_and_old_server_fail_closed(self): self.run_case('rpc')
    def test_manual_query_does_not_change_lifecycle_and_stale_callbacks_are_ignored(self): self.run_case('controller')
    def test_service_diagnostic_never_reads_other_scope_or_caller(self): self.run_case('service')
    def test_stalled_diagnostic_timeout_cannot_block_stop_or_fail_lifecycle(self): self.run_case('isolation')
    def test_eof_discards_partial_line_without_erasing_first_typed_failure(self): self.run_case('eof')


if __name__ == '__main__': unittest.main()
