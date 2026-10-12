"""Run the real SystemUI pin-approval test adapter against moving Android windows."""
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')

STUBS = {
'android/os/SystemClock.java': '''package android.os; public class SystemClock {
 public static long now; public static long elapsedRealtime(){return now;}
 public static long uptimeMillis(){return now;} public static void sleep(long ms){now+=ms;}
}''',
'android/graphics/Rect.java': '''package android.graphics; public class Rect {
 public int left,top,right,bottom; public Rect(){} public Rect(Rect r){set(r.left,r.top,r.right,r.bottom);}
 public void set(int l,int t,int r,int b){left=l;top=t;right=r;bottom=b;}
 public boolean isEmpty(){return left>=right||top>=bottom;} public int centerX(){return (left+right)/2;}
 public int centerY(){return (top+bottom)/2;} public boolean equals(Object o){if(!(o instanceof Rect))return false;
 Rect r=(Rect)o;return left==r.left&&top==r.top&&right==r.right&&bottom==r.bottom;}
}''',
'android/view/InputDevice.java': 'package android.view; public class InputDevice { public static final int SOURCE_TOUCHSCREEN=4098; }',
'android/view/MotionEvent.java': '''package android.view; public class MotionEvent {
 public static final int ACTION_DOWN=0,ACTION_UP=1; public static int live;
 public int action,source; public float x,y; public long down,time;
 public static MotionEvent obtain(long d,long t,int a,float x,float y,int m){MotionEvent e=new MotionEvent();
 e.down=d;e.time=t;e.action=a;e.x=x;e.y=y;live++;return e;} public void setSource(int s){source=s;}
 public void recycle(){live--;}
}''',
'android/view/accessibility/AccessibilityNodeInfo.java': '''package android.view.accessibility;
import android.graphics.Rect; import java.util.*;
public class AccessibilityNodeInfo {
 public static int live; private boolean leased; public String pkg,id; public boolean visible=true,enabled=true,clickable=true;
 public boolean refreshable=true; public Rect bounds=new Rect(); public List<AccessibilityNodeInfo> children=new ArrayList<>();
 public static AccessibilityNodeInfo obtain(AccessibilityNodeInfo n){AccessibilityNodeInfo r=new AccessibilityNodeInfo();
 r.pkg=n.pkg;r.id=n.id;r.visible=n.visible;r.enabled=n.enabled;r.clickable=n.clickable;r.bounds=new Rect(n.bounds);
 r.children=n.children;r.refreshable=n.refreshable;r.leased=true;live++;return r;}
 public CharSequence getPackageName(){return pkg;} public String getViewIdResourceName(){return id;}
 public boolean isVisibleToUser(){return visible;} public boolean isEnabled(){return enabled;}
 public boolean isClickable(){return clickable;} public int getChildCount(){return children.size();}
 public AccessibilityNodeInfo getChild(int i){return obtain(children.get(i));}
 public void getBoundsInScreen(Rect r){r.set(bounds.left,bounds.top,bounds.right,bounds.bottom);}
 public boolean refresh(){return refreshable;}
 public void recycle(){if(!leased)throw new AssertionError("double/unowned node recycle");leased=false;live--;}
 public boolean performAction(int a){throw new AssertionError("accessibility action must never approve pinning");}
}''',
'android/view/accessibility/AccessibilityWindowInfo.java': '''package android.view.accessibility;
public class AccessibilityWindowInfo {public static int live; public int id; public AccessibilityNodeInfo root;
 public AccessibilityWindowInfo(int i,AccessibilityNodeInfo r){id=i;root=r;live++;}
 public int getId(){return id;} public AccessibilityNodeInfo getRoot(){return AccessibilityNodeInfo.obtain(root);}
 public void recycle(){live--;}
}''',
'android/app/ActivityManager.java': '''package android.app; public class ActivityManager {
 public static final int LOCK_TASK_MODE_NONE=0,LOCK_TASK_MODE_LOCKED=1,LOCK_TASK_MODE_PINNED=2;
 public java.util.function.IntSupplier state; public int getLockTaskModeState(){return state.getAsInt();}
}''',
'android/content/Context.java': '''package android.content; public class Context {
 public android.app.ActivityManager manager; public <T>T getSystemService(Class<T> c){return c.cast(manager);}
}''',
'android/app/UiAutomation.java': '''package android.app; import java.util.*; import android.view.*;
import android.view.accessibility.*; public class UiAutomation {
 public java.util.function.Supplier<List<AccessibilityWindowInfo>> windows;
 public java.util.function.Predicate<MotionEvent> inject;
 public List<AccessibilityWindowInfo> getWindows(){return windows.get();}
 public boolean injectInputEvent(MotionEvent e,boolean sync){return inject.test(e);}
}''',
'android/app/Instrumentation.java': '''package android.app; public class Instrumentation {
 public UiAutomation ui=new UiAutomation(); public android.content.Context context=new android.content.Context();
 public UiAutomation getUiAutomation(){return ui;} public android.content.Context getTargetContext(){return context;}
}''',
'org/json/JSONException.java': 'package org.json; public class JSONException extends Exception {}',
'org/json/JSONObject.java': '''package org.json; import java.util.*; public class JSONObject {
 public static final Object NULL=new Object(); public Map<String,Object> data=new LinkedHashMap<>();
 public JSONObject put(String k,Object v)throws JSONException{data.put(k,v);return this;}
 public JSONObject getJSONObject(String k){return (JSONObject)data.get(k);}
 public JSONArray getJSONArray(String k){return (JSONArray)data.get(k);}
 public int getInt(String k){return ((Number)data.get(k)).intValue();}
 public String getString(String k){return (String)data.get(k);}
 public boolean getBoolean(String k){return (Boolean)data.get(k);}
}''',
'org/json/JSONArray.java': '''package org.json; import java.util.*; public class JSONArray {
 public List<Object> data=new ArrayList<>(); public JSONArray put(Object v){data.add(v);return this;}
 public int length(){return data.size();} public Object remove(int i){return data.remove(i);}
 public JSONObject getJSONObject(int i){return (JSONObject)data.get(i);}
}''',
}

HARNESS = '''package dev.loopy.desktop;
import android.app.*; import android.os.SystemClock; import android.view.*;
import android.view.accessibility.*; import org.json.*; import java.util.*;
public class PinApprovalHarness {
 static final String ID="com.android.systemui:id/screen_pinning_ok_button";
 static void check(boolean value,String message){if(!value)throw new AssertionError(message);}
 static class Fixture {
  final Instrumentation runner=new Instrumentation(); final JSONObject evidence=new JSONObject();
  final List<Long> taps=new ArrayList<>(); final List<Integer> targets=new ArrayList<>();
  final String mode; boolean pinned; long pinAt=Long.MAX_VALUE; int pollsAt200;
  Fixture(String m){mode=m;runner.context.manager=new ActivityManager();
   runner.context.manager.state=()->mode.equals("locked")?1:(pinned||SystemClock.now>=pinAt?2:0);
   runner.ui.windows=this::windows;runner.ui.inject=this::inject;
   if(mode.equals("already"))pinned=true;
  }
  List<AccessibilityWindowInfo> windows(){
   long n=SystemClock.now;List<AccessibilityWindowInfo> out=new ArrayList<>();
   if((mode.equals("gone")||mode.equals("gone_success"))&&!taps.isEmpty())return out;
   if(mode.equals("deadline")&&n==200&&++pollsAt200>=2)SystemClock.now=12000;
   int id=mode.equals("unknown_id")?-1:(mode.equals("replaced")&&!taps.isEmpty()?9:7);
   AccessibilityNodeInfo root=new AccessibilityNodeInfo(); root.pkg=mode.equals("foreign")?"other.app":"com.android.systemui";
   AccessibilityNodeInfo b=new AccessibilityNodeInfo(); b.pkg=root.pkg;b.id=ID;
   int x=mode.equals("moving")?(n<300?(int)n:300):0;
   if(mode.equals("fresh_race")&&n==200&&++pollsAt200>=2)x=300;
   if(mode.equals("fresh_race")&&n>200)x=300;
   b.bounds.set(x,20,x+100,80);
   if(mode.equals("hidden")&&n<350)b.visible=false;
   if(mode.equals("disabled")&&n<350)b.enabled=false;
   if(mode.equals("unclickable")&&n<350)b.clickable=false;
   if(mode.equals("refresh_failed")&&n<350)b.refreshable=false;
   if(mode.equals("empty")&&n<350)b.bounds.set(0,0,0,0);
   root.children.add(b);out.add(new AccessibilityWindowInfo(id,root));return out;
  }
  boolean inject(MotionEvent e){
   check(e.source==InputDevice.SOURCE_TOUCHSCREEN,"must inject physical touch source");
   check(e.time>=e.down,"fresh event timestamps required");
   if(e.action==MotionEvent.ACTION_DOWN){taps.add(SystemClock.now);targets.add((int)e.x);
    if(mode.equals("moving"))check(SystemClock.now>=500&&e.x==350,"moving button touched before stable 200ms");
    if(mode.equals("fresh_race"))check(SystemClock.now>=400&&e.x==350,"stale pre-injection bounds touched");
    if(Arrays.asList("hidden","disabled","unclickable","empty","refresh_failed").contains(mode))
     check(SystemClock.now>=550,"unready button touched before stable readiness");
   } else if(e.action==MotionEvent.ACTION_UP){
    if(Arrays.asList("moving","fresh_race","hidden","disabled","unclickable","empty","refresh_failed").contains(mode))pinAt=SystemClock.now+100;
    if(mode.equals("retry")&&taps.size()==2)pinAt=SystemClock.now+100;
    if(mode.equals("gone_success"))pinAt=SystemClock.now+100;
   } else throw new AssertionError("unexpected touch event");
   return !mode.equals("refused");
  }
  void run()throws Exception {
   boolean expected=Arrays.asList("already","moving","fresh_race","hidden","disabled","unclickable","empty","refresh_failed","retry","gone_success").contains(mode);
   boolean success=false;
   try{SystemPinApproval.approve(runner,42,evidence);success=true;}catch(AssertionError failure){if(expected)throw failure;}
   check(success==expected,"injection success must never substitute for actual PIN");
   JSONObject r=evidence.getJSONObject("system_pin_approval");JSONArray samples=r.getJSONArray("samples");
   check(samples.length()>0&&samples.length()<=24,"bounded state evidence missing");
   for(int i=0;i<samples.length();i++)check(samples.getJSONObject(i).getInt("task_id")==42,"foreign task in evidence");
   check(taps.size()<=3,"tap budget exceeded");
   for(int i=1;i<taps.size();i++)check(taps.get(i)-taps.get(i-1)>=300,"retry cooldown violated");
   if(Arrays.asList("gone","replaced").contains(mode))check(taps.size()==1,"retry touched absent/replaced prompt");
   if(Arrays.asList("foreign","already","locked","deadline","unknown_id").contains(mode))check(taps.isEmpty(),"foreign/no-approval touch forbidden");
   if(mode.equals("retry"))check(taps.size()==2,"current known prompt should permit bounded retry");
   if(mode.equals("refused")||mode.equals("never"))check(taps.size()==3,"bounded attempts not exhausted");
   if(!expected)check(SystemClock.now==12000,"approval deadline changed");
   check(AccessibilityNodeInfo.live==0&&AccessibilityWindowInfo.live==0&&MotionEvent.live==0,"Android resource lease leaked");
   check(r.getBoolean("actual_pin")==success,"record must report actual platform PIN");
   System.out.println(mode+": actual PIN="+success+", taps="+taps+", samples="+samples.length()+", elapsed="+SystemClock.now);
  }
 }
 public static void main(String[] args)throws Exception{new Fixture(args[0]).run();}
}
'''


class SystemPinApprovalTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory()
        files = []
        for name, content in {**STUBS, 'dev/loopy/desktop/PinApprovalHarness.java': HARNESS}.items():
            path = Path(cls.temp.name) / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content)
            files.append(path)
        files.append(ROOT / 'android/test/dev/loopy/desktop/SystemPinApproval.java')
        result = subprocess.run([str(JDK/'javac'), '-encoding', 'UTF-8', '-d', cls.temp.name,
                                 *map(str, files)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            cls.temp.cleanup()
            raise AssertionError(result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, *cases):
        for case in cases:
            result = subprocess.run([str(JDK/'java'), '-cp', self.temp.name,
                                     'dev.loopy.desktop.PinApprovalHarness', case],
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_moving_and_fresh_requery_bounds(self):
        self.run_case('moving', 'fresh_race')

    def test_visibility_enabled_clickable_and_nonempty_are_required(self):
        self.run_case('hidden', 'disabled', 'unclickable', 'empty', 'refresh_failed')

    def test_touch_acceptance_or_managed_mode_is_not_ordinary_pin(self):
        self.run_case('never', 'refused', 'locked')

    def test_same_prompt_retry_and_cooldown(self):
        self.run_case('retry')

    def test_disappeared_or_replaced_prompt_is_never_retried(self):
        self.run_case('gone', 'replaced', 'gone_success')

    def test_foreign_package_is_not_touched(self):
        self.run_case('foreign', 'unknown_id')

    def test_fresh_query_cannot_schedule_a_touch_after_deadline(self):
        self.run_case('deadline')

    def test_observed_pin_requires_no_touch(self):
        self.run_case('already')


if __name__ == '__main__':
    unittest.main()
