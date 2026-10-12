"""Exercise the production screen-pinning adapter across Android boundary failures."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")

STUBS = {
"android/app/ActivityManager.java": "package android.app; public class ActivityManager { public static final int LOCK_TASK_MODE_NONE=0, LOCK_TASK_MODE_LOCKED=1, LOCK_TASK_MODE_PINNED=2; public int state; public int getLockTaskModeState(){return state;} }",
"android/app/KeyguardManager.java": "package android.app; public class KeyguardManager { public boolean locked; public boolean isKeyguardLocked(){return locked;} }",
"android/app/Activity.java": "package android.app; public class Activity { public ActivityManager manager=new ActivityManager(); public KeyguardManager guard=new KeyguardManager(); public boolean focus=true, denyStart, denyStop; public int starts, stops; public <T> T getSystemService(Class<T> c){return c.cast(c==ActivityManager.class?manager:guard);} public boolean hasWindowFocus(){return focus;} public void startLockTask(){starts++; if(denyStart)throw new SecurityException();} public void stopLockTask(){stops++; if(denyStop)throw new SecurityException(); manager.state=0;} }",
"android/os/SystemClock.java": "package android.os; public class SystemClock {public static long now; public static long elapsedRealtime(){return now;} }",
"dev/loopy/desktop/LinuxFocusTest.java": """package dev.loopy.desktop;
import android.app.*; import android.os.SystemClock; import java.util.*;
public class LinuxFocusTest {
 static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
 public static void main(String[] args){
  Activity a=new Activity(); List<String> errors=new ArrayList<>(); LinuxFocus f=new LinuxFocus(a,errors::add);
  f.request(); f.poll(false); check(a.starts==0,"unready Linux must never pin Android");
  a.guard.locked=true; f.poll(true); check(a.starts==0,"locked tablet must never pin Android");
  a.guard.locked=false; f.request(); a.focus=false; f.poll(true); check(a.starts==0,"background must never request pinning");
  a.focus=true; f.poll(true); check(a.starts==1&&!f.active(),"request must not falsely claim system approval");
  a.manager.state=2; check(f.active(),"approved screen pin must be observed"); check(f.release()&&a.stops==1&&!f.active(),"emergency must release actual pin");
  f.request(); f.release(); f.poll(true); check(a.starts==1,"canceled request must not repin after recovery");
  a.denyStart=true; f.request(); f.poll(true); check(!errors.isEmpty()&&!f.active(),"refused API must remain recoverable");
  a.denyStart=false; f.request(); SystemClock.now=31000; f.poll(false); check(a.starts==2,"timed out readiness must not pin");
  a.manager.state=2; a.denyStop=true; check(!f.release()&&f.active(),"failed unpin must not report release");
  System.out.println("Linux focus boundary failures preserve escape and platform truth");
 }
}
"""
}

class LinuxFocusTests(unittest.TestCase):
    def test_android_pinning_failures_and_emergency_recovery(self):
        with tempfile.TemporaryDirectory() as tmp:
            files=[]
            for name, content in STUBS.items():
                path=Path(tmp)/name; path.parent.mkdir(parents=True,exist_ok=True); path.write_text(content); files.append(path)
            source=ROOT/"android/src/dev/loopy/desktop/LinuxFocus.java"
            if source.exists(): files.append(source)
            result=subprocess.run([str(JDK/"bin/javac"),"-encoding","UTF-8","-d",tmp,*map(str,files)],capture_output=True,text=True,timeout=30)
            self.assertEqual(result.returncode,0,result.stderr)
            result=subprocess.run([str(JDK/"bin/java"),"-cp",tmp,"dev.loopy.desktop.LinuxFocusTest"],capture_output=True,text=True,timeout=15)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)

if __name__ == "__main__": unittest.main()
