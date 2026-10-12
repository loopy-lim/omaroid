"""Actual Java input adapters/jobs and guest dispatch; no device or APK build."""
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
SOURCE = ROOT / "android/src/dev/loopy/desktop"
KEYS = {66: "Return", 67: "BackSpace", 112: "Delete", 61: "Tab", 111: "Escape",
        19: "Up", 20: "Down", 21: "Left", 22: "Right", 122: "Home", 123: "End",
        92: "Prior", 93: "Next"}
WINDOWS = {"fullscreen": "fullscreen toggle", "floating": "floating toggle",
           "focus-left": "focus left", "focus-right": "focus right",
           "focus-up": "focus up", "focus-down": "focus down",
           "resize-grow-width": "resize grow width 24 px",
           "resize-shrink-width": "resize shrink width 24 px",
           "resize-grow-height": "resize grow height 24 px",
           "resize-shrink-height": "resize shrink height 24 px", "close": "kill",
           "scale-100": "output * scale 1", "scale-125": "output * scale 1.25",
           "scale-150": "output * scale 1.5", "scale-175": "output * scale 1.75", "scale-200": "output * scale 2"}

STUBS = {
    "android/content/Context.java": '''package android.content;
public class Context { private final java.io.File directory;
public Context(java.io.File path){directory=path;}
public Context getApplicationContext(){return this;}
public java.io.File getFilesDir(){return directory;} }''',
    "android/os/Looper.java": '''package android.os;
public final class Looper {public static Looper getMainLooper(){return new Looper();}}''',
    "android/os/Handler.java": '''package android.os;
public final class Handler {public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;}}''',
    "org/json/JSONObject.java": r'''package org.json;
public class JSONObject {private final java.util.Map<String,Object> data=new java.util.LinkedHashMap<>();
public JSONObject put(String key,Object value){data.put(key,value);return this;}
private static String quote(String value){StringBuilder out=new StringBuilder("\"");
for(char c:value.toCharArray()){if(c=='"'||c=='\\')out.append('\\').append(c);
else if(c<32)out.append(String.format("\\u%04x",(int)c));else out.append(c);}return out.append('"').toString();}
public String toString(){StringBuilder out=new StringBuilder("{");boolean first=true;
for(java.util.Map.Entry<String,Object> item:data.entrySet()){if(!first)out.append(',');first=false;
out.append(quote(item.getKey())).append(':');Object v=item.getValue();out.append(v instanceof String?quote((String)v):v);}
return out.append('}').toString();}}''',
    "dev/loopy/desktop/RuntimeResult.java": '''package dev.loopy.desktop;
public class RuntimeResult {public int exitCode=0;public String stdout="{}",stderr="";}''',
    "dev/loopy/desktop/RuntimeSession.java": '''package dev.loopy.desktop;
public class RuntimeSession implements AutoCloseable {
public static final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1);
public RuntimeSession(android.content.Context c){}
public RuntimeResult run(java.util.List<String> a,long timeout)throws InterruptedException{
entered.countDown();Thread.sleep(200);return new RuntimeResult();}public void close(){} }''',
}

IME_HARNESS = r'''package dev.loopy.desktop;
import java.nio.file.*;import java.util.*;import java.lang.reflect.*;import java.util.function.IntPredicate;
import android.view.KeyEvent;import android.view.InputDevice;
public final class TabletImeHarness {
static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
static boolean call(DesktopCommands commands,String method,Class<?> type,Object value)throws Exception{
 try{return Boolean.TRUE.equals(commands.getClass().getMethod(method,type).invoke(commands,value));}
 catch(NoSuchMethodException missing){throw new AssertionError("Missing ordered IME/window dispatch",missing);}}
static boolean text(DesktopCommands commands,String text,int backspaces)throws Exception{
 try{return Boolean.TRUE.equals(commands.getClass().getMethod("input",String.class,int.class).invoke(commands,text,backspaces));}
 catch(InvocationTargetException failure){throw new AssertionError("User IME input escaped as an exception",failure.getCause());}}
static KeyEvent event(int action,int code,int device){return new KeyEvent(1,1,action,code,0,0,device,0,0,InputDevice.SOURCE_KEYBOARD);}
static List<Path> jobs(Path root)throws Exception{Path dir=root.resolve("wayland");if(!Files.exists(dir))return new ArrayList<>();
 try(java.util.stream.Stream<Path> paths=Files.list(dir)){return paths.filter(p->p.toString().endsWith(".json")).sorted().toList();}}
public static void main(String[] args)throws Exception{
 Path root=Paths.get(args[1]);List<String> errors=Collections.synchronizedList(new ArrayList<>());
 try(DesktopCommands commands=new DesktopCommands(new android.content.Context(root.toFile()),errors::add)){
 commands.session("session-1");String mode=args[0];int expected=0;long submittedBefore=0,submittedAfter=0;
 if(mode.equals("generation")){
 try{commands.getClass().getMethod("session",String.class,boolean.class).invoke(commands,"session-1",true);}
 catch(NoSuchMethodException missing){throw new AssertionError("Omarchy command generation fencing missing",missing);}
 commands.query("get_tree",value->{});check(RuntimeSession.entered.await(1,java.util.concurrent.TimeUnit.SECONDS),"worker did not enter delayed query");
 submittedBefore=System.nanoTime();commands.workspace("3");check(text(commands,"a".repeat(9000),0),"text rejected");
 submittedAfter=System.nanoTime();expected=4;
 }
 else if(mode.equals("chunks")){String value="a".repeat(4095)+"😀한글".repeat(600);
 check(text(commands,value,2),"bounded Unicode paste rejected");expected=3;}
 else if(mode.equals("escaped")){check(text(commands,"\u0001".repeat(3999)+"\n",0),"escaped input rejected");expected=2;}
 else if(mode.equals("reject")){check(!text(commands,"a".repeat(65537),0),"oversized input accepted");
 check(!text(commands,"x\u0000y",0),"NUL input accepted");check(!text(commands,"\ud800",0),"malformed Unicode accepted");}
 else if(mode.equals("order")||mode.equals("replace")){
 commands.query("get_tree",value->{});check(RuntimeSession.entered.await(1,java.util.concurrent.TimeUnit.SECONDS),"worker did not enter delayed query");
 check(text(commands,"한글😀",0),"text rejected");check(call(commands,"imeKey",int.class,67),"backspace rejected");
 check(call(commands,"imeKey",int.class,112),"delete rejected");check(call(commands,"imeKey",int.class,66),"enter rejected");expected=4;
 if(mode.equals("replace")){commands.session("session-2");expected=0;}}
 else if(mode.equals("keys")){for(int code:new int[]{66,67,112,61,111,19,20,21,22,122,123,92,93})
 check(call(commands,"imeKey",int.class,code),"known IME key rejected");
 check(!call(commands,"imeKey",int.class,3),"Android HOME intercepted");expected=13;}
 else if(mode.equals("window")){for(String name:new String[]{"fullscreen","floating","focus-left","focus-right","focus-up","focus-down",
 "resize-grow-width","resize-shrink-width","resize-grow-height","resize-shrink-height","close",
 "scale-100","scale-125","scale-150","scale-175","scale-200"})
 check(call(commands,"window",String.class,name),"window operation rejected");
 check(!call(commands,"window",String.class,"kill; exec sh"),"arbitrary Sway commands accepted");expected=16;}
 else if(mode.equals("pairs")){
 Class<?> type;try{type=Class.forName("dev.loopy.desktop.ImeKeyRouter");}catch(ClassNotFoundException missing){throw new AssertionError("IME key-pair router missing",missing);}
 Constructor<?> constructor=type.getDeclaredConstructor(IntPredicate.class);constructor.setAccessible(true);
 Object router=constructor.newInstance((IntPredicate)code->{try{return call(commands,"imeKey",int.class,code);}catch(Exception e){throw new AssertionError(e);}});
 Method key=type.getDeclaredMethod("key",KeyEvent.class);key.setAccessible(true);
 for(KeyEvent e:new KeyEvent[]{event(0,66,1),event(1,66,1),event(0,67,2),event(1,67,2)})
 check(Boolean.TRUE.equals(key.invoke(router,e)),"balanced IME pair not consumed");
 check(!Boolean.TRUE.equals(key.invoke(router,event(1,66,1))),"duplicate UP consumed");
 check(!Boolean.TRUE.equals(key.invoke(router,event(0,3,1))),"HOME stolen");expected=2;}
 else if(mode.equals("reject-key")){
 Class<?> type=Class.forName("dev.loopy.desktop.ImeKeyRouter");
 Constructor<?> constructor=type.getDeclaredConstructor(IntPredicate.class);constructor.setAccessible(true);
 Object router=constructor.newInstance((IntPredicate)code->false);
 Method route;try{route=type.getDeclaredMethod("route",KeyEvent.class,java.util.function.Predicate.class);}
 catch(NoSuchMethodException missing){throw new AssertionError("Missing rejection barrier for semantic IME keys",missing);}
 route.setAccessible(true);java.util.function.Predicate<KeyEvent> fallback=e->{throw new AssertionError("Rejected IME key leaked to JNI fallback");};
 check(!Boolean.TRUE.equals(route.invoke(router,event(0,66,1),fallback)),"rejected ENTER accepted");
 check(!Boolean.TRUE.equals(route.invoke(router,event(1,66,1),fallback)),"unadmitted UP accepted");}
 long until=System.nanoTime()+3_000_000_000L;while(jobs(root).size()<expected&&System.nanoTime()<until)Thread.sleep(10);
 Thread.sleep(250);check(jobs(root).size()==expected,"wrong job count: "+jobs(root).size()+" errors="+errors);
 for(Path path:jobs(root)){
 String content=Files.readString(path);
 if(mode.equals("generation")){
 java.util.regex.Matcher stamp=java.util.regex.Pattern.compile("\"created_ns\":([0-9]+)").matcher(content);
 check(stamp.find(),"Omarchy record has no submission clock");long created=Long.parseLong(stamp.group(1));
 check(created>=submittedBefore&&created<=submittedAfter,"delayed publication adopted a newer compositor generation");
 }
 System.out.println(content);
 }
 if(!mode.equals("reject"))check(errors.isEmpty(),"unexpected dispatch error: "+errors);
 }} }
'''

TOUCH_HARNESS = r'''package dev.loopy.desktop;
import android.view.*;import java.util.*;
public final class TabletTouchHarness {
static MotionEvent event(int action,long time,float[][] points){MotionEvent.PointerProperties[] p=new MotionEvent.PointerProperties[points.length];
MotionEvent.PointerCoords[] c=new MotionEvent.PointerCoords[points.length];for(int i=0;i<points.length;i++){
p[i]=new MotionEvent.PointerProperties();p[i].id=(int)points[i][0];c[i]=new MotionEvent.PointerCoords();c[i].x=points[i][1];c[i].y=points[i][2];}
return MotionEvent.obtain(0,time,action,points.length,p,c,0,0,1,1,1,0,InputDevice.SOURCE_TOUCHSCREEN,0);}
static void send(TerminalInput input,int action,long time,float[]...points){if(!input.touch(event(action,time,points)))throw new AssertionError("touch not accepted");}
public static void main(String[] args){TerminalInput input=new TerminalInput();float[] first={7,100,100},second={11,120,100};
String mode=args[0];send(input,0,0,first);
if(mode.equals("tap")){if(!NativeBridge.pointers.isEmpty())throw new AssertionError("tap emitted a press before gesture disambiguation");send(input,1,100,first);}
else if(mode.equals("drag")){send(input,2,30,new float[]{7,130,150});send(input,3,40,new float[]{7,135,155});send(input,1,50,first);}
else {send(input,5|(1<<8),10,first,second);
if(mode.equals("scroll")||mode.equals("cancel"))send(input,2,30,new float[]{7,90,80},new float[]{11,110,80});
if(mode.equals("cancel")){input.release();send(input,3,40,first,second);}
else{send(input,6,50,first,second);send(input,1,60,second);}}
for(String value:NativeBridge.pointers)System.out.println("P "+value);
for(String value:NativeBridge.scrolls)System.out.println("S "+value);}
}'''


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class TabletInputHostTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix="loopy-tablet-host-")
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.directory = Path(cls.tmp.name)
        cls.ime = cls.directory / "ime"
        cls.touch = cls.directory / "touch"
        files = []
        for name, content in STUBS.items():
            path = cls.directory / "stubs" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
            files.append(path)
        harness = cls.directory / "TabletImeHarness.java"
        harness.write_text(IME_HARNESS)
        files += [harness, SOURCE / "DesktopCommands.java",
                  ROOT / "tests/java/terminal-fixtures/android/view/KeyEvent.java",
                  ROOT / "tests/java/input-fixtures/android/view/InputDevice.java"]
        files += [SOURCE / "GuestCommandErrors.java", SOURCE / "GuestReadySettings.java"]
        files += list((ROOT / "tests/java/guest-error-fixtures").rglob("*.java"))
        files += [SOURCE / name for name in ("ImeInputPolicy.java", "ImeKeyRouter.java") if (SOURCE / name).exists()]
        cls.compile(cls.ime, files)
        harness = cls.directory / "TabletTouchHarness.java"
        harness.write_text(TOUCH_HARNESS)
        files = list((ROOT / "tests/java/terminal-fixtures").rglob("*.java"))
        files += [SOURCE / name for name in ("TerminalInput.java", "KeyboardRouter.java", "PointerRouter.java",
                  "GestureRecognizer.java", "InputSettings.java", "EvdevKeys.java")]
        files.append(harness)
        files.append(ROOT / "tests/java/TerminalInputTests.java")
        cls.compile(cls.touch, files)

    @classmethod
    def compile(cls, output, files):
        output.mkdir()
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(output), *map(str, files)],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def ime_jobs(self, mode):
        with tempfile.TemporaryDirectory(prefix="loopy-tablet-jobs-") as directory:
            result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.ime),
                                    "dev.loopy.desktop.TabletImeHarness", mode, directory],
                                    capture_output=True, text=True, timeout=8)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertTrue(all(len(line.encode()) <= 16384 for line in result.stdout.splitlines()), "guest job exceeds file bound")
            return [json.loads(line) for line in result.stdout.splitlines() if line.strip()]

    def touch_events(self, mode):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.touch),
                                 "dev.loopy.desktop.TabletTouchHarness", mode],
                                capture_output=True, text=True, timeout=8)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result.stdout.splitlines()

    def test_long_unicode_ime_paste_is_bounded_and_lossless(self):
        jobs = self.ime_jobs("chunks")
        self.assertEqual("".join(job["text"] for job in jobs), "a" * 4095 + "😀한글" * 600)
        self.assertTrue(all(len(job["text"].encode()) <= 4096 for job in jobs))
        self.assertEqual([job["backspaces"] for job in jobs], [2, 0, 0])

    def test_invalid_and_oversized_ime_input_is_declined_without_crash_or_partial_jobs(self):
        self.assertEqual(self.ime_jobs("reject"), [])

    def test_json_escaped_ime_paste_stays_within_guest_file_bound(self):
        jobs = self.ime_jobs("escaped")
        self.assertEqual("".join(job["text"] for job in jobs), "\u0001" * 3999 + "\n")

    def test_committed_text_enter_and_deletion_wait_in_one_ordered_worker(self):
        self.assertEqual(self.ime_jobs("order"), [
            {"action": "input", "text": "한글😀", "backspaces": 0},
            {"action": "ime-key", "key": "BackSpace"}, {"action": "ime-key", "key": "Delete"},
            {"action": "ime-key", "key": "Return"}])

    def test_old_session_discards_pending_ime_text_and_special_keys(self):
        self.assertEqual(self.ime_jobs("replace"), [])

    def test_omarchy_records_capture_submission_before_the_delayed_worker(self):
        jobs = self.ime_jobs("generation")
        self.assertEqual(jobs[0]['action'], 'workspace')
        self.assertEqual(''.join(job['text'] for job in jobs[1:]), 'a' * 9000)
        self.assertEqual(len({job['created_ns'] for job in jobs[1:]}), 1)

    def test_ime_special_keys_are_allowlisted_and_android_home_passes(self):
        self.assertEqual(self.ime_jobs("keys"), [{"action": "ime-key", "key": key} for key in KEYS.values()])

    def test_ime_down_up_dispatches_one_balanced_guest_key_pair(self):
        self.assertEqual(self.ime_jobs("pairs"), [{"action": "ime-key", "key": "Return"},
                                                  {"action": "ime-key", "key": "BackSpace"}])

    def test_window_controls_cannot_submit_arbitrary_sway_commands(self):
        self.assertEqual(self.ime_jobs("window"), [{"action": "window", "operation": name} for name in WINDOWS])

    def test_rejected_semantic_ime_key_never_falls_back_to_native_dispatch(self):
        self.assertEqual(self.ime_jobs("reject-key"), [])

    def test_touchscreen_tap_is_click_on_up(self):
        self.assertEqual(self.touch_events("tap"), ["P 100.0:100.0:272:true:0.0", "P 100.0:100.0:272:false:0.0"])

    def test_touchscreen_drag_cancel_releases_once_at_last_position(self):
        self.assertEqual(self.touch_events("drag"), ["P 100.0:100.0:272:true:0.0",
                         "P 130.0:150.0:0:false:0.0", "P 135.0:155.0:272:false:0.0"])

    def test_two_finger_touchscreen_scroll_has_no_accidental_click(self):
        self.assertEqual(self.touch_events("scroll"), ["S 100.0:100.0:10.0:20.0"])

    def test_two_finger_touchscreen_tap_is_one_right_click(self):
        self.assertEqual(self.touch_events("right"), ["P 100.0:100.0:273:true:0.0", "P 100.0:100.0:273:false:0.0"])

    def test_touchscreen_focus_loss_cancels_multi_gesture_without_click(self):
        self.assertEqual(self.touch_events("cancel"), ["S 100.0:100.0:10.0:20.0"])

    def test_existing_keyboard_mouse_and_focus_contracts_remain_balanced(self):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.touch),
                                 "dev.loopy.desktop.TerminalInputTests"], capture_output=True, text=True, timeout=8)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_ime_policy_uses_java8_collections_available_on_android28(self):
        with tempfile.TemporaryDirectory(prefix="loopy-ime-api28-") as output:
            files = [SOURCE / "ImeInputPolicy.java",
                     ROOT / "tests/java/terminal-fixtures/android/view/KeyEvent.java",
                     ROOT / "tests/java/input-fixtures/android/view/InputDevice.java"]
            result = subprocess.run([str(JDK / "bin/javac"), "--release", "8", "-d", output, *map(str, files)],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, "IME policy requires a newer collections runtime:\n" + result.stderr)


class GuestTabletDispatchTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = ROOT / "guest/desktop/usr/local/lib/loopy/desktop_actions.py"
        spec = importlib.util.spec_from_file_location("tablet_actions", path)
        cls.actions = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.actions)

    def test_guest_ime_keys_select_only_literal_semantic_injection(self):
        for key in KEYS.values():
            with self.subTest(key=key), patch.object(self.actions.loopy_input, "inject") as inject:
                try:
                    self.actions.execute({"action": "ime-key", "key": key})
                except ValueError as missing:
                    self.fail("Allowlisted IME key is rejected: " + str(missing))
                inject.assert_called_once_with(key=key)

    def test_guest_window_controls_use_only_literal_sway_commands(self):
        for name, command in WINDOWS.items():
            with self.subTest(name=name), patch.object(self.actions.ui, "sway") as sway:
                try:
                    self.actions.execute({"action": "window", "operation": name})
                except ValueError as missing:
                    self.fail("Allowlisted window action is rejected: " + str(missing))
                sway.assert_called_once_with(command)

    def test_guest_rejects_unknown_ime_or_window_payloads(self):
        for job in ({"action": "ime-key", "key": "Return; exec sh"}, {"action": "ime-key", "key": "Home", "extra": 1},
                    {"action": "window", "operation": "exec sh"}, {"action": "window", "operation": "close", "id": 4}):
            with self.subTest(job=job), self.assertRaises(ValueError):
                self.actions.execute(job)


if __name__ == "__main__":
    unittest.main()
