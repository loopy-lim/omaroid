"""Current explicit consent and bounded capture ownership, without opening a microphone."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'android/src/dev/loopy/desktop/DesktopMicrophone.java'
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
HARNESS = r'''package dev.loopy.desktop;
import java.io.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
public class MicrophoneCase {
 static void check(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
 static void waitFor(java.util.function.BooleanSupplier done) throws Exception {
  long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
  while(!done.getAsBoolean() && System.nanoTime()<end) Thread.sleep(2);
  check(done.getAsBoolean(),"bounded state transition");
 }
 static class Hardware implements DesktopMicrophone.Capture {
  final AtomicInteger started=new AtomicInteger(),closed=new AtomicInteger(),reads=new AtomicInteger();
  volatile boolean allowed=true; boolean failClose; int pattern=23; CountDownLatch entered,release;
  public void start() { started.incrementAndGet(); }
  public boolean allowed() { return allowed; }
  public int read(byte[] bytes) throws Exception {
   if(entered!=null) {
    entered.countDown(); boolean interrupted=false;
    while(true) try { release.await(); break; } catch(InterruptedException e) { interrupted=true; }
    if(interrupted) Thread.currentThread().interrupt();
   }
   if(reads.getAndIncrement()!=0) return 0;
   for(int i=0;i<960;i++) bytes[i]=(byte)(i%pattern);
   return 960;
  }
  public void close() { closed.incrementAndGet();if(failClose)throw new IllegalStateException("owned capture close failure"); }
 }
 static class Pipe implements DesktopMicrophone.Endpoint {
  final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
  final AtomicInteger closed=new AtomicInteger(),discarded=new AtomicInteger(); boolean full; volatile long epoch=1;
  public long captureEpoch() { return epoch; }
  public void discard() { discarded.incrementAndGet(); }
  public int write(byte[] data,int size) { if(full)return 0;bytes.write(data,0,size);return size; }
  public void close() { closed.incrementAndGet(); }
 }
 static class Factory implements DesktopMicrophone.Factory {
  final Hardware hardware=new Hardware(); final Pipe pipe=new Pipe();
  final AtomicInteger opened=new AtomicInteger(); CountDownLatch endpointEntered,endpointRelease;
  public DesktopMicrophone.Endpoint endpoint(String activation) throws Exception {
   if(endpointEntered!=null) { endpointEntered.countDown(); endpointRelease.await(); }
   return pipe;
  }
  public DesktopMicrophone.Capture capture() { opened.incrementAndGet();return hardware; }
 }
 static DesktopMicrophone create(Factory f) { return new DesktopMicrophone("session-current",f,state->{}); }
 static long approve(DesktopMicrophone m) { return m.request("session-current",true); }
 public static void main(String[] args) throws Exception {
  Factory f=new Factory(); DesktopMicrophone m=create(f);
  try { switch(args[0]) {
   case "off":
    check(f.opened.get()==0,"binding opened microphone");
    check(!m.authorize(approve(m),"session-current",true,false),"permission denial accepted");
    Thread.sleep(30);check(f.opened.get()==0 && f.pipe.bytes.size()==0,"denied capture allocated/wrote");break;
   case "stale":
    check(m.request("old-session",true)==0,"stale request accepted");
    long old=approve(m);m.stop();
    check(!m.authorize(old,"session-current",true,true),"cancelled consent revived capture");
    long current=approve(m);
    check(!m.authorize(current,"old-session",true,true),"stale session approval accepted");
    check(f.opened.get()==0,"stale approval allocated");break;
   case "background":
    check(m.request("session-current",false)==0,"background request accepted");
    check(!m.authorize(approve(m),"session-current",false,true),"background callback accepted");
    check(f.opened.get()==0,"background callback allocated");break;
   case "capture":
    check(m.authorize(approve(m),"session-current",true,true),"current consent rejected");
    waitFor(()->f.pipe.bytes.size()==960);m.stop();
    check(m.awaitStopped(500),"normal capture teardown exceeded bound");
    check(f.hardware.started.get()==1 && f.hardware.closed.get()==1 && f.pipe.closed.get()==1,"ownership not released once");
    byte[] actual=f.pipe.bytes.toByteArray();for(int i=0;i<960;i++)check(actual[i]==(byte)(i%23),"PCM changed");
    Thread.sleep(30);check(f.pipe.bytes.size()==960,"off state emitted PCM");break;
   case "read-race":
    f.hardware.entered=new CountDownLatch(1);f.hardware.release=new CountDownLatch(1);
    check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    check(f.hardware.entered.await(1,TimeUnit.SECONDS),"read not reached");m.stop();f.hardware.release.countDown();
    check(m.awaitStopped(500),"raced stop exceeded bound");
    check(f.pipe.bytes.size()==0,"late read leaked after stop");break;
   case "endpoint-race":
    f.endpointEntered=new CountDownLatch(1);f.endpointRelease=new CountDownLatch(1);
    check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    check(f.endpointEntered.await(1,TimeUnit.SECONDS),"endpoint not reached");m.stop();f.endpointRelease.countDown();
    check(m.awaitStopped(500),"pending endpoint teardown exceeded bound");
    check(f.opened.get()==0,"cancelled endpoint opened recorder");break;
   case "backpressure":
    f.pipe.full=true;check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    waitFor(()->m.state().equals("unavailable"));check(m.awaitStopped(500),"full FIFO teardown exceeded bound");
    check(f.hardware.closed.get()==1 && f.pipe.bytes.size()==0,"full FIFO retained recording");break;
   case "revoked":
    f.hardware.allowed=false;check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    waitFor(()->m.state().equals("unavailable"));check(m.awaitStopped(500),"revocation teardown exceeded bound");
    check(f.hardware.started.get()==0 && f.pipe.bytes.size()==0,"revoked permission started or delivered capture");break;
   case "closed":
    long pending=approve(m);m.close();
    check(!m.authorize(pending,"session-current",true,true),"closed session revived");
    check(m.request("session-current",true)==0 && f.opened.get()==0,"headless/recreated owner inherited consent");break;
   case "close-failure":
    f.hardware.failClose=true;check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    waitFor(()->f.pipe.bytes.size()==960);m.stop();
    check(m.awaitStopped(500),"failed release stranded worker ownership");
    check(f.pipe.closed.get()==1,"recorder close failure stranded source");break;
   case "armed":
    f.pipe.epoch=0;check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    waitFor(()->m.state().equals("armed"));Thread.sleep(40);
    check(f.opened.get()==0 && f.pipe.bytes.size()==0,"idle armed source recorded");m.stop();
    check(m.awaitStopped(500),"armed teardown exceeded bound");break;
   case "pause-resume":
    f.pipe.epoch=0;check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    waitFor(()->m.state().equals("armed"));f.pipe.epoch=1;waitFor(()->f.pipe.bytes.size()==960);
    f.pipe.epoch=0;waitFor(()->m.state().equals("armed"));
    check(f.hardware.closed.get()==1,"idle consumer retained recorder");
    int drained=f.pipe.discarded.get();f.hardware.reads.set(0);f.hardware.pattern=31;f.pipe.epoch=2;
    waitFor(()->f.pipe.bytes.size()==1920);m.stop();check(m.awaitStopped(500),"resumed teardown exceeded bound");
    check(f.pipe.discarded.get()>drained && f.opened.get()==2,"resume reused recorder or stale FIFO");
    byte[] fresh=f.pipe.bytes.toByteArray();for(int i=0;i<960;i++)check(fresh[960+i]==(byte)(i%31),"old PCM replayed");break;
   case "idle-read-race":
    f.hardware.entered=new CountDownLatch(1);f.hardware.release=new CountDownLatch(1);
    check(m.authorize(approve(m),"session-current",true,true),"enable failed");
    check(f.hardware.entered.await(1,TimeUnit.SECONDS),"read not reached");f.pipe.epoch=0;f.hardware.release.countDown();
    waitFor(()->m.state().equals("armed"));check(f.pipe.bytes.size()==0,"late idle read leaked");break;
   default: throw new AssertionError("unknown case");
  } } finally { m.close();check(m.awaitStopped(500),"final owner teardown exceeded bound"); }
  m.close();check(m.awaitStopped(500),"final owner teardown exceeded bound");System.out.println("PASS "+args[0]);
 }
}'''


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class DesktopMicrophoneTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not SOURCE.is_file():
            return
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-microphone-policy-')
        cls.base = Path(cls.temp.name)
        harness = cls.base / 'MicrophoneCase.java'
        harness.write_text(HARNESS)
        run = subprocess.run([str(JDK/'bin/javac'), '-d', str(cls.base), str(SOURCE), str(harness)],
                             capture_output=True, text=True, timeout=20)
        if run.returncode:
            cls.temp.cleanup()
            raise AssertionError(run.stdout + run.stderr)

    @classmethod
    def tearDownClass(cls):
        if hasattr(cls, 'temp'): cls.temp.cleanup()

    def run_case(self, name):
        self.assertTrue(SOURCE.is_file(), 'No current-consent microphone owner exists')
        run = subprocess.run([str(JDK/'bin/java'), '-cp', str(self.base), 'dev.loopy.desktop.MicrophoneCase', name],
                             capture_output=True, text=True, timeout=5)
        self.assertEqual(run.returncode, 0, run.stdout + run.stderr)
        self.assertEqual(run.stdout.strip(), 'PASS ' + name)

    def test_off_and_denied_permission_never_allocate_recorder(self): self.run_case('off')
    def test_cancelled_consent_and_stale_session_never_allocate(self): self.run_case('stale')
    def test_background_permission_callback_cannot_enable(self): self.run_case('background')
    def test_current_consent_delivers_pcm_and_stops_within_bound(self): self.run_case('capture')
    def test_late_read_after_stop_cannot_emit_pcm(self): self.run_case('read-race')
    def test_stop_during_source_startup_cannot_open_recorder(self): self.run_case('endpoint-race')
    def test_full_fifo_stops_capture_without_replay_queue(self): self.run_case('backpressure')
    def test_revocation_before_start_cannot_deliver_capture(self): self.run_case('revoked')
    def test_session_close_rejects_late_consent_and_recreation(self): self.run_case('closed')
    def test_recorder_release_failure_still_retires_source_and_worker(self): self.run_case('close-failure')
    def test_enabled_idle_source_stays_armed_without_recorder(self): self.run_case('armed')
    def test_consumer_pause_releases_and_resume_drains_before_fresh_recorder(self): self.run_case('pause-resume')
    def test_late_pcm_after_consumer_stops_is_discarded(self): self.run_case('idle-read-race')


if __name__ == '__main__': unittest.main()
