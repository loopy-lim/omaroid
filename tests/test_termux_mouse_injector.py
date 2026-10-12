"""Run the real fixed Java sequence against host Android API boundary fixtures."""
import os
from pathlib import Path
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'tools/LoopyFixedMouseInjector.java'
JAVA = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
NONCE = 'ab' * 16
STUBS = {
 'android/os/Process.java': '''package android.os; public final class Process {
 public static int myUid(){return Integer.getInteger("uid",2000);} }''',
 'android/os/SystemClock.java': '''package android.os; public final class SystemClock {
 public static long uptimeMillis(){return System.nanoTime()/1000000L;}
 public static void sleep(long millis){try{Thread.sleep(millis);}catch(InterruptedException e){throw new RuntimeException(e);}} }''',
 'android/view/InputEvent.java': '''package android.view; public class InputEvent {}''',
 'android/view/KeyCharacterMap.java': '''package android.view; public final class KeyCharacterMap {
 public static final int VIRTUAL_KEYBOARD=-1; }''',
 'android/view/InputDevice.java': '''package android.view; public final class InputDevice {
 public static final int SOURCE_MOUSE_RELATIVE=0x20004; private final int id;
 private InputDevice(int id){this.id=id;} public int getId(){return id;}
 public static InputDevice getDevice(int id){return Boolean.getBoolean("missing"+id)?null:new InputDevice(id);}
 public boolean isVirtual(){return !Boolean.getBoolean("physical"+id);} }''',
 'android/view/MotionEvent.java': '''package android.view; public final class MotionEvent extends InputEvent {
 public static final int ACTION_DOWN=0,ACTION_UP=1,ACTION_MOVE=2,ACTION_BUTTON_PRESS=11,ACTION_BUTTON_RELEASE=12;
 public static final int BUTTON_PRIMARY=1,TOOL_TYPE_MOUSE=3,AXIS_RELATIVE_X=27,AXIS_RELATIVE_Y=28;
 public static final class PointerProperties {public int id,toolType;}
 public static final class PointerCoords {public float x,y,pressure,size,rx,ry;
 public void setAxisValue(int axis,float value){if(axis==27)rx=value;else if(axis==28)ry=value;else throw new AssertionError();}}
 public int action,buttons,device,source,actionButton,tool; public long down,time; public PointerCoords c;
 public static MotionEvent obtain(long down,long time,int action,int count,PointerProperties[] p,PointerCoords[] c,
 int meta,int buttons,float xp,float yp,int device,int edges,int source,int flags){
 if(count!=1||meta!=0||edges!=0||flags!=0)throw new AssertionError(); MotionEvent e=new MotionEvent();
 e.down=down;e.time=time;e.action=action;e.buttons=buttons;e.device=device;e.source=source;e.c=c[0];e.tool=p[0].toolType;return e;}
 public void setActionButton(int button){actionButton=button;} public int getDeviceId(){return device;}
 public int getSource(){return source;} public int getButtonState(){return buttons;} public void recycle(){} }''',
 'android/hardware/input/InputManagerGlobal.java': '''package android.hardware.input;
 import android.view.*; public final class InputManagerGlobal {
 private int count; public static InputManagerGlobal getInstance(){return new InputManagerGlobal();}
 public boolean injectInputEvent(InputEvent input,int mode){MotionEvent e=(MotionEvent)input;count++;
 if(Boolean.getBoolean("block")){try{Thread.sleep(10000);}catch(InterruptedException x){}}
 System.out.println("EVENT "+e.action+","+e.buttons+","+e.device+","+e.source+","+e.actionButton+","+e.c.x+","+e.c.y+","+e.c.rx+","+e.c.ry+","+mode+","+e.tool);
 return count!=Integer.getInteger("reject",-1); } }''',
}


class FixedMouseInjectorTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not SOURCE.exists(): return
        cls.tmp = tempfile.TemporaryDirectory(); cls.directory = Path(cls.tmp.name)
        cls.addClassCleanup(cls.tmp.cleanup)
        paths = []
        for name, text in STUBS.items():
            path = cls.directory / name; path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text); paths.append(str(path))
        result = subprocess.run([str(JAVA/'javac'),'-d',str(cls.directory),*paths,str(SOURCE)],capture_output=True,text=True)
        if result.returncode: raise AssertionError(result.stderr)

    def execute(self, *properties, args=None):
        self.assertTrue(SOURCE.is_file(), 'bounded fixed mouse injector is missing')
        result = subprocess.run([str(JAVA/'java'),*['-D'+p for p in properties],'-cp',str(self.directory),
            'LoopyFixedMouseInjector',*(args if args is not None else ['--nonce',NONCE])],
            capture_output=True,text=True,timeout=4)
        rows = [[float(v) for v in line[6:].split(',')] for line in result.stdout.splitlines() if line.startswith('EVENT ')]
        return result,rows

    def test_exact_bounded_relative_motion_and_balanced_primary_buttons(self):
        result,rows = self.execute()
        self.assertEqual(result.returncode,0,result.stdout+result.stderr)
        self.assertEqual(len(rows),72)
        self.assertEqual(sum(r[0]==0 for r in rows),12); self.assertEqual(sum(r[0]==1 for r in rows),12)
        motion=[r for r in rows if r[0]==2]; self.assertEqual(len(motion),24)
        self.assertEqual(sum(r[5] for r in motion),0); self.assertEqual(sum(r[6] for r in motion),0)
        self.assertTrue(all(abs(r[5])<=2 and abs(r[6])<=1 and r[5:7]==r[7:9] for r in motion))
        self.assertTrue(all(r[2]==0 and r[3]==0x20004 and r[9]==0 and r[10]==3 for r in rows))
        self.assertTrue(all(r[1]==(1 if r[0] in (0,11) else 0) for r in rows))
        self.assertTrue(all(r[4]==(1 if r[0] in (11,12) else 0) for r in rows))
        self.assertIn('"physical":false',result.stdout)

    def test_only_existing_virtual_zero_or_builtin_minus_one_can_be_used(self):
        result,rows=self.execute('physical0=true'); self.assertEqual(result.returncode,0)
        self.assertTrue(rows and all(r[2]==-1 for r in rows))
        for props in (('physical0=true','physical-1=true'),('missing0=true','missing-1=true')):
            result,rows=self.execute(*props); self.assertNotEqual(result.returncode,0); self.assertEqual(rows,[])

    def test_shell_identity_and_nonce_only_arguments_fail_before_injection(self):
        result,rows=self.execute('uid=10323'); self.assertNotEqual(result.returncode,0); self.assertEqual(rows,[])
        for args in ([],['--nonce','invalid'],['--nonce',NONCE,'320','200'],['text','public']):
            result,rows=self.execute(args=args); self.assertNotEqual(result.returncode,0); self.assertEqual(rows,[])

    def test_failed_button_press_attempts_release_and_never_reports_success(self):
        result,rows=self.execute('reject=3')
        self.assertNotEqual(result.returncode,0)
        self.assertEqual(rows[-1][0:2],[1,0])
        self.assertNotIn('"status":"INJECTED"',result.stdout)

    def test_blocked_framework_call_is_bounded_by_watchdog(self):
        before=time.monotonic(); result,rows=self.execute('block=true')
        self.assertLess(time.monotonic()-before,3)
        self.assertNotEqual(result.returncode,0)
        self.assertIn('"status":"TIMEOUT"',result.stdout)


if __name__=='__main__': unittest.main()
