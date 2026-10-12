"""Real Shell.Connection and wire/input policy; Android, FD and display are doubles.

The nonblocking OS adapter returns EAGAIN after an actual FRAME prefix, never
blocks a write syscall. This tests actor scheduling, not physical input latency.
"""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'android/src/dev/loopy/desktop'
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


def block(source, signature):
    if source.count(signature) != 1:
        raise AssertionError('ambiguous actual actor seam')
    start = source.index(signature); at = source.index('{', start); end = at + 1; depth = 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth: raise AssertionError('unterminated actual actor seam')
    return source[start:end]


STUBS = {
    'android/content/Context.java': 'package android.content; public class Context {}',
    'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
    'android/os/Bundle.java': '''package android.os; public class Bundle extends java.util.HashMap<String,Object> {
 public void putString(String k,String v){put(k,v);}public void putBinder(String k,IBinder v){put(k,v);}
 public boolean getBoolean(String k){return Boolean.TRUE.equals(get(k));} }''',
    'android/os/SystemClock.java': '''package android.os; import dev.loopy.desktop.AndroidInsideFramePacingTests.Env;
 public final class SystemClock {public static long elapsedRealtime(){return Env.current.now;}public static long uptimeMillis(){return elapsedRealtime();}}''',
    'android/net/Credentials.java': '''package android.net; public class Credentials {private final int p,u;
 public Credentials(int p,int u,int g){this.p=p;this.u=u;}public int getUid(){return u;}public int getPid(){return p;}}''',
    'android/net/LocalSocket.java': '''package android.net;import java.io.*;import dev.loopy.desktop.AndroidInsideFramePacingTests.Env;
 public class LocalSocket {private final FileDescriptor fd;public LocalSocket(FileDescriptor f){fd=f;}
 public FileDescriptor getFileDescriptor(){return fd;}public Credentials getPeerCredentials(){return new Credentials(Env.current.peerPid,Env.current.peerUid,0);}
 public void shutdownInput()throws IOException{}public void shutdownOutput()throws IOException{}public void close()throws IOException{} }''',
    'android/system/ErrnoException.java': '''package android.system; public class ErrnoException extends Exception {
 public final int errno;public ErrnoException(String ignored,int e){super("fixed-test-errno");errno=e;}}''',
    'android/system/StructStat.java': 'package android.system;public class StructStat {public long st_dev,st_ino;public int st_mode;}',
    'android/system/StructPollfd.java': 'package android.system;public class StructPollfd {public java.io.FileDescriptor fd;public short events,revents;}',
    'android/system/OsConstants.java': '''package android.system;public final class OsConstants {
 public static final int EAGAIN=11,EINTR=4,F_SETFL=4,F_GETFL=3,O_NONBLOCK=2048,POLLIN=1,POLLOUT=4,POLLERR=8,POLLNVAL=32;
 public static boolean S_ISSOCK(int v){return v==49152;} }''',
    'android/system/Os.java': '''package android.system;import java.io.*;import dev.loopy.desktop.AndroidInsideFramePacingTests.Env;
 public final class Os {public static StructStat fstat(FileDescriptor f){return Env.current.stat();}
 public static int fcntlInt(FileDescriptor f,int c,int v){return 0;}
 public static int write(FileDescriptor f,byte[] b,int o,int n)throws ErrnoException{return Env.current.write(b,o,n);}
 public static int read(FileDescriptor f,byte[] b,int o,int n)throws ErrnoException{return Env.current.read(b,o,n);}
 public static int poll(StructPollfd[] p,int t)throws ErrnoException{return Env.current.poll(p,t);}
 public static void close(FileDescriptor f)throws ErrnoException{Env.current.closed();} }''',
    'android/view/InputEvent.java': '''package android.view; public class InputEvent {public int displayId;public void setDisplayId(int d){displayId=d;}}''',
    'android/view/InputDevice.java': 'package android.view;public final class InputDevice {public static final int SOURCE_KEYBOARD=257,SOURCE_MOUSE=8194;}',
    'android/view/KeyEvent.java': '''package android.view;public class KeyEvent extends InputEvent {
 public static final int ACTION_DOWN=0,ACTION_UP=1,FLAG_FROM_SYSTEM=8,META_CAPS_LOCK_ON=1,META_NUM_LOCK_ON=2,
 META_SHIFT_LEFT_ON=4,META_SHIFT_RIGHT_ON=8,META_CTRL_LEFT_ON=16,META_CTRL_RIGHT_ON=32,META_ALT_LEFT_ON=64,META_ALT_RIGHT_ON=128,META_META_LEFT_ON=256,META_META_RIGHT_ON=512;
 public final int action,scanCode;public KeyEvent(long d,long e,int a,int k,int r,int m,int id,int s,int f,int source){action=a;scanCode=s;}
 public static int getMaxKeyCode(){return 30;}public static int normalizeMetaState(int v){return v;} }''',
    'android/view/MotionEvent.java': '''package android.view;public class MotionEvent extends InputEvent {
 public static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_HOVER_MOVE=7,ACTION_SCROLL=8,ACTION_BUTTON_PRESS=11,ACTION_BUTTON_RELEASE=12,
 BUTTON_PRIMARY=1,BUTTON_SECONDARY=2,BUTTON_TERTIARY=4,BUTTON_BACK=8,BUTTON_FORWARD=16,TOOL_TYPE_MOUSE=3,AXIS_HSCROLL=10,AXIS_VSCROLL=9;
 public int action,actionButton;public static class PointerProperties{public int id,toolType;}
 public static class PointerCoords{public float x,y,pressure,size;public void setAxisValue(int a,float v){}}
 public static MotionEvent obtain(long d,long e,int a,int c,PointerProperties[] p,PointerCoords[] q,int m,int b,float xp,float yp,int id,int edge,int source,int flags){MotionEvent v=new MotionEvent();v.action=a;return v;}
 public void setActionButton(int b){actionButton=b;}public void recycle(){} }''',
    'android/hardware/input/InputManagerGlobal.java': '''package android.hardware.input;import android.view.InputEvent;import dev.loopy.desktop.AndroidInsideFramePacingTests.Env;
 public final class InputManagerGlobal {public static InputManagerGlobal getInstance(){return new InputManagerGlobal();}
 public boolean injectInputEvent(InputEvent e,int mode,int uid){return Env.current.inject(e,mode,uid);} }''',
    'dev/loopy/desktop/EvdevKeys.java': 'package dev.loopy.desktop;final class EvdevKeys {static int fromAndroid(int code){return code==30?30:0;}}',
    'dev/loopy/desktop/AndroidInsideFocus.java': '''package dev.loopy.desktop;final class AndroidInsideFocus {
 interface WindowFocus{boolean focused(android.os.IBinder token)throws Exception;}void addTransactionCodes(android.os.Bundle b){} }''',
}


SHELL_PREFIX = '''package dev.loopy.desktop;
import android.content.Context;import android.net.*;import android.os.*;import android.system.*;
import java.io.*;import java.nio.*;import java.util.*;import java.util.concurrent.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;import dev.loopy.desktop.AndroidInsideWire.*;
import dev.loopy.desktop.AndroidInsideWire.Reader;import dev.loopy.desktop.AndroidInsideWire.Writer;
final class AndroidInsideShell {
 final String session="session-1";final long generation=1;final int appUid=10330;
 final AndroidInsideTaskGroup taskGroup=new AndroidInsideTaskGroup(session,generation);
 final Context context=new Context();final AndroidInsideFocus focus=new AndroidInsideFocus();
 final BackendIdentity backend=new BackendIdentity(2000,500,2,1,127,Collections.singleton(30));
 final Set<Connection> connections=new HashSet<>(),unresolved=new HashSet<>();final Set<String> windows=new HashSet<>();
 volatile boolean stopping;Connection connection;Thread actor;
 static long birth(int p,int u){return AndroidInsideFramePacingTests.Env.current.birth;}
 Bundle authority(){return new Bundle();}
 final class ExternalProvider {Bundle call(String method,Bundle request){Bundle b=new Bundle();b.put(method.equals("focus")?"focused":"released",true);return b;}
  public void close(){AndroidInsideFramePacingTests.Env.current.providerClosed=true;} }
 AndroidInsideShell start()throws Exception{FileDescriptor fd=new FileDescriptor();connection=new Connection(new LocalSocket(fd),fd,"fixed-test-grant");connections.add(connection);
  actor=new Thread(()->{connection.run();connections.remove(connection);},"actual-connection-actor");actor.start();return this;}
 void stopActor(){connection.stop();}void join(long millis)throws Exception{actor.join(millis);}
 boolean finished(){return !actor.isAlive();}boolean quarantined(){return unresolved.contains(connection);}
 boolean cleanup(){return connection.taskRemoved&&connection.displayRemoved&&connection.inputsReleased&&connection.focusReleased;}
'''


DISPLAY_PREFIX = '''package dev.loopy.desktop;
import java.util.*;import android.content.Context;import dev.loopy.desktop.AndroidInsideProtocol.*;
final class AndroidInsideDisplay {
 interface PeerGuard{void check()throws Exception;}
 static final class Pixels{final Geometry geometry;final byte[] bytes;Pixels(Geometry g,byte[] b){geometry=g;bytes=b;}}
 final Stamp stamp;final Target target;final PeerGuard peer;final AndroidInsideTargetGuard.SharedTasks shared;Geometry g;boolean focused,removed,released;int emitted;
 AndroidInsideTargetGuard.Ticket ticket;
 AndroidInsideDisplay(Context c,Stamp s,Target t,Geometry g,PeerGuard p,AndroidInsideFocus f,AndroidInsideFocus.WindowFocus w,int uid)throws Exception{
  this(c,s,t,g,p,f,w,uid,AndroidInsideTargetGuard.NONE);}
 AndroidInsideDisplay(Context c,Stamp s,Target t,Geometry g,PeerGuard p,AndroidInsideFocus f,AndroidInsideFocus.WindowFocus w,int uid,AndroidInsideTargetGuard.SharedTasks shared)throws Exception{
  stamp=s;target=t;this.g=g;peer=p;this.shared=shared;ticket=AndroidInsideTargetGuard.admit(descriptor(),snapshot(),shared);}
 boolean sharedTask(AndroidInsideTargetGuard.Descriptor d,AndroidInsideTargetGuard.TaskRecord row)throws Exception{peer.check();return ticket.mayShare(d,row);}
 static Target resolve(Context c,Target t,int uid){return t;}
 AndroidInsideTargetGuard.Descriptor descriptor(){return new AndroidInsideTargetGuard.Descriptor(target.component,target.uid,0,0,null,0);}
 AndroidInsideTargetGuard.Snapshot snapshot(){return new AndroidInsideTargetGuard.Snapshot(true,257,AndroidInsideFramePacingTests.Env.current.prior
  ?Collections.singletonList(new AndroidInsideTargetGuard.TaskRecord(131,0,target.uid,target.component,target.component)):Collections.emptyList());}
 void create()throws Exception{peer.check();}void focus(){focused=true;}
 TaskObservation launch(String url)throws Exception{peer.check();ticket=ticket.recheck(descriptor(),snapshot());ticket.started(0);ticket.claim(7,Collections.singletonList(row()));return observe();}
 AndroidInsideTargetGuard.TaskRecord row(){return new AndroidInsideTargetGuard.TaskRecord(42,7,target.uid,target.component,target.component);}
 TaskLease lease(){return new TaskLease(stamp,target,42,7);}Geometry geometry(){return g;}
 TaskObservation observe()throws Exception{peer.check();return observeOwned();}
 TaskObservation observeOwned()throws Exception{check(ticket.mayRemove(row()),"inside-task-identity");return new TaskObservation(lease(),target.uid,true,true,focused&&!AndroidInsideFramePacingTests.Env.current.foreignFocus);}
 Pixels pixels(boolean acquire)throws Exception{observe();AndroidInsideFramePacingTests.Env env=AndroidInsideFramePacingTests.Env.current;
  env.captureCalls++;if(!acquire){env.noAcquireCalls++;return null;}if(!focused||emitted>=(env.twoFrames?3:2))return null;
  emitted++;return new Pixels(g,new byte[g.width*g.height*4]);}
 void resize(Geometry next)throws Exception{peer.check();g=next;focused=false;AndroidInsideFramePacingTests.Env.current.resizeApplied.countDown();}
 boolean removeOwnedTask(){if(!ticket.mayRemove(row()))return false;removed=!AndroidInsideFramePacingTests.Env.current.removeFails;AndroidInsideFramePacingTests.Env.current.taskRemoval.countDown();return removed;}
 boolean releaseDisplay(){released=removed;return released;}
'''


class FramePacingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name); sources = []
        for path, source in STUBS.items():
            dest = cls.directory / path; dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(source); sources.append(str(dest))
        shell = (JAVA / 'AndroidInsideShell.java').read_text()
        connection = block(shell, 'private final class Connection')
        # Entire current actor, including constructor/SendGuard and actual read/handle/retirement.
        fixture = cls.directory / 'dev/loopy/desktop/AndroidInsideShell.java'
        fixture.write_text(SHELL_PREFIX + block(shell, 'enum Stage') + '\n'
            + block(shell, 'static String failureCode(Throwable failure)') + '\n'
            + block(shell, 'static String failureLine(Stage stage, Throwable failure, long sequence)') + '\n'
            + block(shell, 'private void quarantine(Connection failed)') + '\n' + connection + '\n}\n')
        sources.append(str(fixture))
        display = (JAVA / 'AndroidInsideDisplay.java').read_text()
        codes = display[display.index('    private static final java.util.Set<String> FIXED_CODES'):
                        display.index('    /** Carries a constructor-validated constant')]
        fixture = cls.directory / 'dev/loopy/desktop/AndroidInsideDisplay.java'
        fixture.write_text(DISPLAY_PREFIX + codes + block(display, 'static final class FixedFailure extends Exception')
            + '\n' + block(display, 'static void check(boolean allowed, String fixedCode)') + '\n}\n')
        sources.append(str(fixture))
        # After-return instrumentation retains the exact encoded payload from the real delivery body.
        delivery = (JAVA / 'AndroidInsideFrameDelivery.java').read_text()
        fixture = cls.directory / 'dev/loopy/desktop/AndroidInsideFrameDeliveryActual.java'
        fixture.write_text(delivery.replace('AndroidInsideFrameDelivery', 'AndroidInsideFrameDeliveryActual'))
        sources.append(str(fixture))
        fixture = cls.directory / 'dev/loopy/desktop/AndroidInsideFrameDelivery.java'
        fixture.write_text('''package dev.loopy.desktop;
import dev.loopy.desktop.AndroidInsideProtocol.*;import dev.loopy.desktop.AndroidInsideWire.Message;
public final class AndroidInsideFrameDelivery {
 public interface Witness{TaskObservation observe()throws Exception;}
 public static Message offer(AndroidInsideBrokerPolicy policy,Frame frame,byte[] pixels,boolean compact,Witness witness)throws Exception{
  Message result=AndroidInsideFrameDeliveryActual.offer(policy,frame,pixels,compact,witness::observe);
  AndroidInsideFramePacingTests.Env.current.offered(result);return result;}
}''')
        sources.append(str(fixture))
        names = ['AndroidInsideUri','AndroidInsideProtocol','AndroidInsideWire','AndroidInsideBrokerPolicy',
                 'AndroidInsideFrameCodec','AndroidInsideSendGuard',
                 'AndroidInsideInput','AndroidInsideTargetGuard','AndroidInsideTaskGroup']
        if (JAVA / 'AndroidInsidePacketWriter.java').is_file(): names.append('AndroidInsidePacketWriter')
        sources.extend(str(JAVA / (name + '.java')) for name in names)
        sources.append(str(ROOT / 'tests/java/AndroidInsideFramePacingTests.java'))
        result = subprocess.run([str(JDK / 'javac'), '-encoding','UTF-8','--release','8','-d',str(cls.directory),*sources],
                                capture_output=True,text=True,timeout=30)
        if result.returncode: raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'),'-cp',str(self.directory),
            'dev.loopy.desktop.AndroidInsideFramePacingTests',case],capture_output=True,text=True,timeout=15)
        self.assertEqual(result.returncode,0,result.stderr)

    def test_key_apply_precedes_blocked_frame_completion(self): self.exercise('key')
    def test_pointer_apply_precedes_blocked_frame_completion(self): self.exercise('pointer')
    def test_early_lia_never_retires_partial_frame(self): self.exercise('early')
    def test_final_byte_lia_is_accepted_after_flush(self): self.exercise('final')
    def test_second_command_cannot_grow_reply_queue(self): self.exercise('reservation')
    def test_resize_keeps_old_frame_bytes_and_ack_order(self): self.exercise('resize')
    def test_close_completes_old_frame_then_exact_lia(self): self.exercise('close')
    def test_eof_retires_without_waiting_for_frame_gate(self): self.exercise('eof')
    def test_stop_retires_without_waiting_for_frame_gate(self): self.exercise('stop')
    def test_send_guard_fd_peer_birth_and_budget_fail_closed(self): self.exercise('transport')
    def test_actual_policy_refuses_foreign_scope_focus_sequence_key(self): self.exercise('authority')
    def test_prior_task_is_refused_by_real_ticket(self): self.exercise('prior')
    def test_down_obligation_survives_transport_failure_and_quarantine(self): self.exercise('retirement')
    def test_actual_encoder_bytes_and_short_eintr_eagain_writes(self): self.exercise('bytes')
    def test_actual_zlib_encoder_bytes_and_short_retry_writes(self): self.exercise('bytes-zlib')
    def test_idle_pollerr_poisons_writer_after_focus_ack(self): self.exercise('pollerr')
    def test_idle_poll_exception_poisons_writer_after_focus_ack(self): self.exercise('pollexception')


if __name__ == '__main__': unittest.main()
