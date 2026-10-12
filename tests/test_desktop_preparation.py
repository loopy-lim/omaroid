"""Exercise the actual controller while the expensive guest preflight is controlled."""
from pathlib import Path
import subprocess
import tempfile
import unittest

from tests.test_terminal_graphics_lifecycle import ROOT, JDK, CONTROLLER, STUBS

PREPARED = '''package dev.loopy.desktop;
import android.content.Context; import java.util.UUID; import java.util.concurrent.CountDownLatch;
final class PreparedDesktop implements AutoCloseable {
 static volatile boolean fail, wait, linkage;
 static CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
 static volatile int closed;
 final RuntimeSession session; final DisplayProfile profile; final String token;
 PreparedDesktop(Context c,DisplayProfile p){session=new RuntimeSession(c);profile=p;token=p==DisplayProfile.TERMINAL?"":UUID.randomUUID().toString();}
 static PreparedDesktop prepare(Context c,DisplayProfile p)throws Exception {
  PreparedDesktop value=new PreparedDesktop(c,p);
  if(wait){entered.countDown(); boolean done=false;while(!done){try{release.await();done=true;}catch(InterruptedException ignored){}}}
  if(linkage){value.close();throw new NoSuchMethodError("Android core method absent");}
  if(fail){value.close();throw new java.io.IOException("missing image");}return value;
 }
 RuntimeResult runPersistent(NativeGraphicsServer graphics)throws Exception{return session.runPersistent(profile.command);}
 public void close(){closed++;session.close();}
}
'''

CASE = '''package dev.loopy.desktop;
import android.content.Context; import java.util.concurrent.*; import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
public final class DesktopPreparationCase {
 static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
 static void prepare(TerminalController c,Consumer<PreparedDesktop> ok,Consumer<String> failure)throws Exception {
  try{TerminalController.class.getMethod("prepare",DisplayProfile.class,Consumer.class,Consumer.class).invoke(c,DisplayProfile.DESKTOP,ok,failure);}
  catch(NoSuchMethodException missing){throw new AssertionError("desktop transitions lack preflight that preserves the active guest");}
 }
 public static void main(String[] ignored)throws Exception {
  NativeGraphicsServer.confirmed=true;RuntimeSession.blocking=true;
  TerminalController controller=new TerminalController(new Context(),text->{});
  try {
   controller.start(DisplayProfile.DESKTOP);
   check(RuntimeSession.entered.await(3,TimeUnit.SECONDS),"initial guest did not start");
   String original=controller.desktopToken();
   PreparedDesktop.fail=true;CountDownLatch rejected=new CountDownLatch(1);
   prepare(controller,value->{throw new AssertionError("failed preflight accepted");},error->rejected.countDown());
   check(rejected.await(3,TimeUnit.SECONDS),"preflight failure was lost");
   check(controller.running()&&original.equals(controller.desktopToken()),"failed preflight terminated or replaced current work");
   PreparedDesktop.fail=false;PreparedDesktop.linkage=true;CountDownLatch incompatible=new CountDownLatch(1);
   prepare(controller,value->{throw new AssertionError("incompatible runtime accepted");},error->{check(error.contains("Android core method absent"),"lost actual linkage failure");incompatible.countDown();});
   check(incompatible.await(3,TimeUnit.SECONDS),"linkage error silently leaves desktop preparing forever");
   check(!controller.preparing()&&controller.running()&&original.equals(controller.desktopToken()),"linkage failure changed existing guest or left pending state");
   PreparedDesktop.linkage=false;PreparedDesktop.wait=true;AtomicInteger callbacks=new AtomicInteger();
   prepare(controller,value->{callbacks.incrementAndGet();value.close();},error->callbacks.incrementAndGet());
   check(PreparedDesktop.entered.await(3,TimeUnit.SECONDS),"controlled preflight did not enter");
   try{TerminalController.class.getMethod("cancelPreparation").invoke(controller);}
   catch(NoSuchMethodException missing){throw new AssertionError("cancelled transition can still replace a session");}
   PreparedDesktop.wait=false;CountDownLatch current=new CountDownLatch(1);
   prepare(controller,value->{check(controller.running(),"preparation stopped active session");value.close();current.countDown();},error->{throw new AssertionError(error);});
   PreparedDesktop.release.countDown();
   check(current.await(3,TimeUnit.SECONDS),"latest preflight never completed");
   check(callbacks.get()==0,"cancelled/stale preflight callback was delivered");
   check(controller.running()&&original.equals(controller.desktopToken()),"successful preparation prematurely replaced the old desktop");
   check(PreparedDesktop.closed>=3,"unused or failed preparation leaked its owned session");
  } finally {controller.close();}
 }
}
'''


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class DesktopPreparationTests(unittest.TestCase):
    def test_failure_cancellation_and_latest_request_preserve_current_work(self):
        with tempfile.TemporaryDirectory(prefix='loopy-prepared-desktop-') as directory:
            output = Path(directory)
            sources = [CONTROLLER, ROOT / 'android/src/dev/loopy/desktop/DisplayProfile.java',
                       ROOT / 'android/src/dev/loopy/desktop/RuntimeResult.java']
            for relative, source in {**STUBS, 'dev/loopy/desktop/PreparedDesktop.java': PREPARED,
                                     'dev/loopy/desktop/DesktopPreparationCase.java': CASE}.items():
                path = output / relative; path.parent.mkdir(parents=True, exist_ok=True); path.write_text(source)
                sources.append(path)
            compiled = subprocess.run([str(JDK / 'bin/javac'), '-encoding', 'UTF-8', '-d', directory, *map(str, sources)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            executed = subprocess.run([str(JDK / 'bin/java'), '-cp', directory, 'dev.loopy.desktop.DesktopPreparationCase'],
                                      capture_output=True, text=True, timeout=15)
            self.assertEqual(executed.returncode, 0, executed.stdout + executed.stderr)
