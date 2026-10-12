"""Actual Java stop/invoke bodies; Handler, worker, RPC and Hub are boundary doubles.

This does not establish Binder, Android timing, child reaping or device cleanup.
The policy-only controller suite cannot observe the adapter's stopIssued latch.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
SOURCE = ROOT / 'android/src/dev/loopy/desktop/AndroidInsideHostController.java'


def method(source, signature):
    if source.count(signature) != 1:
        raise AssertionError('ambiguous actual controller method: ' + signature)
    start = source.index(signature); body = source.index('{', start); depth = 1; end = body + 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth:
        raise AssertionError('unterminated actual controller method')
    return source[start:end]


FIXTURE = r'''
package dev.loopy.desktop;
import java.io.IOException;
import java.util.ArrayList;
import java.util.function.Consumer;

final class AndroidInsideStopRetryController {
    // Actual production Model and adapter method bodies are inserted here.
    POLICY
    static final class Queue {
        final ArrayList<Runnable> jobs=new ArrayList<>();
        void execute(Runnable job) { jobs.add(job); }
        void runOne() { if(jobs.isEmpty())throw new AssertionError("no queued operation");jobs.remove(0).run(); }
    }
    static final class Main {
        final ArrayList<Runnable> timers=new ArrayList<>();
        void post(Runnable job) { job.run(); }
        void postDelayed(Runnable job,long delay) { timers.add(job); }
        void runTimer() { if(timers.isEmpty())throw new AssertionError("no scheduled poll");timers.remove(0).run(); }
    }
    static final class SystemClock { static long elapsedRealtime() { return 100; } }
    static final class Process { static int myPid() { return 42; } static int myUid() { return 10330; } }
    static final class Context {
        static final class Info { String sourceDir="/data/app/fixed/base.apk"; }
        Info getApplicationInfo() { return new Info(); }
    }
    static final class AndroidInsideBuild { static final String ID="fixed"; }
    static final class AndroidInsideShell { static long birth(int pid,int uid) { return 99; } }
    static final class AndroidInsideAppHub {
        static void quiesce(String session) { }
        static void active(Context context,String session) throws IOException { }
    }
    static final class AndroidInsideHostRpc {
        static final class Reply {
            final String state; final int pid; final long birth,generation; final boolean cleanup;
            Reply(String s,long g) { state=s;generation=g;pid=42;birth=99;cleanup=false; }
        }
        static final class Client {
            boolean failStop;
            final ArrayList<Long> stopGenerations=new ArrayList<>(),statusGenerations=new ArrayList<>();
            Reply stop(long generation) throws IOException {
                stopGenerations.add(generation);
                if(failStop) { failStop=false;throw new IOException("fixed unavailable"); }
                return new Reply("CLEANUP_PENDING",generation);
            }
            Reply status(long generation) { statusGenerations.add(generation);return new Reply("CLEANUP_PENDING",generation); }
            Reply start(String session,int uid,int pid,long birth,String source,String id,long generation,Object owner) {
                throw new AssertionError("STOP test attempted START");
            }
        }
    }
    final Context context=new Context(); final Main main=new Main(); final Queue worker=new Queue();
    final Model model=new Model(); final Object owner=new Object();
    final ArrayList<Consumer<Boolean>> stops=new ArrayList<>();
    String hubToken="session-a",failure="";
    AndroidInsideHostRpc.Client client=new AndroidInsideHostRpc.Client();
    boolean closed,rpcBusy,stopIssued; long stopDeadline,startDeadline,rpcSerial;
    AndroidInsideStopRetryController() {
        long ticket=model.refresh("session-a",true,true,true,2000);
        if(!model.bound(ticket,71) || !model.observe(ticket,71,"READY",42,99,false))
            throw new AssertionError("actual model setup failed");
    }
    void watchDeadline(long ticket,long generation,long deadline,String reason,
            java.util.function.BooleanSupplier pending) { }
    void retireHub() { throw new AssertionError("unproven clean retirement"); }
    METHODS
}
'''


class StopRetryTests(unittest.TestCase):
    def run_case(self, case):
        source = SOURCE.read_text()
        policy = source.split('// BEGIN PURE POLICY\n', 1)[1].split('// END PURE POLICY', 1)[0]
        methods = '\n'.join(method(source, signature) for signature in (
            'public void stop(Consumer<Boolean> completed)', 'private void beginStop()',
            'private void invoke(boolean start,boolean stop)', 'private void schedule(long ticket,long generation)',
            'private void finishStops(boolean clean)', 'private void failed(long ticket,String code)'))
        with tempfile.TemporaryDirectory() as directory:
            target = Path(directory) / 'AndroidInsideStopRetryController.java'
            target.write_text(FIXTURE.replace('    POLICY', policy).replace('    METHODS', methods))
            compiled = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', directory, str(target),
                str(ROOT / 'tests/java/AndroidInsideStopRetryTests.java')], capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run([str(JDK / 'java'), '-cp', directory,
                'dev.loopy.desktop.AndroidInsideStopRetryTests', case], capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_explicit_retry_resends_stop_after_rpc_failure_same_generation(self): self.run_case('retry')
    def test_rpc_busy_prevents_concurrent_duplicate_stop(self): self.run_case('busy')
    def test_successful_stop_uses_status_for_automatic_cleanup_poll(self): self.run_case('poll')


if __name__ == '__main__': unittest.main()
