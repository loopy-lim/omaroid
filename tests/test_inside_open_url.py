"""Actual Java packet decoder and Display launch body; public URI fixtures only.

Platform stubs observe Intent fields without Android execution. No page-loading proof.
"""
import base64
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
JAVA=ROOT/'android/src/dev/loopy/desktop'
JDK=Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')


def block(source, signature):
    if source.count(signature)!=1: raise AssertionError('ambiguous real launch seam')
    start=source.index(signature); at=source.index('{',start); end=at+1; depth=1
    while depth and end<len(source): depth+=(source[end]=='{')-(source[end]=='}');end+=1
    if depth: raise AssertionError('unterminated real launch seam')
    return source[start:end]


STUBS={
 'android/net/Uri.java':'package android.net; public final class Uri {private final String raw; private Uri(String v){raw=v;} public static Uri parse(String v){return new Uri(v);} public String toString(){return raw;} }',
 'android/os/Bundle.java':'package android.os; public class Bundle {public int displayId;}',
 'android/os/SystemClock.java':'package android.os; public class SystemClock {public static long elapsedRealtime(){return 1;} public static void sleep(long v){throw new AssertionError("unexpected wait");}}',
 'android/content/ComponentName.java':'''package android.content; public final class ComponentName {
 private final String p,c; public ComponentName(String p,String c){this.p=p;this.c=c;}
 public static ComponentName unflattenFromString(String v){int i=v.indexOf('/');return new ComponentName(v.substring(0,i),v.substring(i+1));}
 public String getPackageName(){return p;} public String flattenToString(){return p+"/"+c;}}''',
 'android/content/Intent.java':'''package android.content; import android.net.Uri; import java.util.*; public class Intent {
 public static final String ACTION_MAIN="android.intent.action.MAIN",ACTION_VIEW="android.intent.action.VIEW",CATEGORY_LAUNCHER="android.intent.category.LAUNCHER",CATEGORY_BROWSABLE="android.intent.category.BROWSABLE";
 public static final int FLAG_ACTIVITY_NEW_TASK=0x10000000,FLAG_ACTIVITY_MULTIPLE_TASK=0x08000000;
 private final String action;private ComponentName component;private Uri data;private int flags;private final Set<String> categories=new HashSet<>();
 public Intent(String a){action=a;} public Intent(String a,Uri d){action=a;data=d;}
 public Intent addCategory(String c){categories.add(c);return this;} public Intent setComponent(ComponentName c){component=c;return this;}
 public Intent addFlags(int f){flags|=f;return this;} public Intent setData(Uri d){data=d;return this;}
 public String getAction(){return action;}public ComponentName getComponent(){return component;}public Uri getData(){return data;}
 public String getDataString(){return data==null?null:data.toString();}public int getFlags(){return flags;}public Set<String> getCategories(){return categories;}}''',
 'android/content/pm/ApplicationInfo.java':'package android.content.pm; public class ApplicationInfo {public int uid;}',
 'android/content/pm/ActivityInfo.java':'package android.content.pm; public class ActivityInfo {public ApplicationInfo applicationInfo;public String packageName;}',
 'android/app/ActivityOptions.java':'package android.app;import android.os.Bundle;public class ActivityOptions {private final Bundle b=new Bundle();public static ActivityOptions makeBasic(){return new ActivityOptions();}public ActivityOptions setLaunchDisplayId(int v){b.displayId=v;return this;}public Bundle toBundle(){return b;}}',
}


DISPLAY_PREFIX='''package dev.loopy.desktop;
import android.app.ActivityOptions;import android.content.*;import android.content.pm.*;import android.os.*;
import java.lang.reflect.Method;import java.util.*;import dev.loopy.desktop.AndroidInsideProtocol.*;
final class AndroidInsideDisplay {
 interface PeerGuard{void check() throws Exception;}
 Target target; int displayId=7,taskId; PeerGuard peer=()->{}; Object tasks;Method start;
 AndroidInsideTargetGuard.Ticket ticket;AndroidInsideTargetGuard.Descriptor current;
 final AndroidInsideTargetGuard.SharedTasks shared=AndroidInsideTargetGuard.NONE;
 List<AndroidInsideTargetGuard.TaskRecord> before=Collections.emptyList();int starts,guards;Intent sent;Bundle options;
 AndroidInsideDisplay(Target t) throws Exception{target=t;current=descriptorFor(t,"/data/app/public/base.apk");ticket=AndroidInsideTargetGuard.admit(current,snapshot());tasks=this;
 start=getClass().getDeclaredMethod("start",Object.class,String.class,String.class,Intent.class,String.class,Object.class,String.class,int.class,int.class,Object.class,Bundle.class,int.class);}
 static AndroidInsideTargetGuard.Descriptor descriptorFor(Target t,String source){String p=t.component.substring(0,t.component.indexOf('/'));String actual="com.google.android.apps.chrome.ChromeTabbedActivity";
 return new AndroidInsideTargetGuard.Descriptor(new AndroidInsideTargetGuard.Activity(t.component,p,source,t.uid,4,0,actual,0,true,true,true,null),new AndroidInsideTargetGuard.Activity(p+"/"+actual,p,source,t.uid,4,0,null,0,true,true,true,null));}
 public int start(Object app,String caller,String attribution,Intent intent,String type,Object result,String who,int request,int flags,Object profiler,Bundle bundle,int user){starts++;sent=intent;options=bundle;return 0;}
 void guardDisplay(){guards++;}List<?> rows(){return Collections.emptyList();}
 AndroidInsideTargetGuard.Descriptor descriptor(){return current;}
 AndroidInsideTargetGuard.Snapshot snapshot(){return new AndroidInsideTargetGuard.Snapshot(true,257,before);}
 Object ownRow(boolean wait,boolean claim){String p=target.component.substring(0,target.component.indexOf('/'));String real=p+"/com.google.android.apps.chrome.ChromeTabbedActivity";
 taskId=ticket.claim(displayId,Collections.singletonList(new AndroidInsideTargetGuard.TaskRecord(42,displayId,target.uid,target.component,real,real,target.component)));return new Row(target,real);}
 static final class Row{public ActivityInfo topActivityInfo=new ActivityInfo();public ComponentName baseActivity,topActivity;public boolean isRunning=true,isVisible=true;
 Row(Target t,String real){topActivityInfo.applicationInfo=new ApplicationInfo();topActivityInfo.applicationInfo.uid=t.uid;topActivityInfo.packageName=t.component.substring(0,t.component.indexOf('/'));baseActivity=ComponentName.unflattenFromString(t.component);topActivity=ComponentName.unflattenFromString(real);}}
 static Object field(Object o,String name)throws Exception{return o.getClass().getField(name).get(o);}
 TaskObservation observe(){return new TaskObservation(new TaskLease(new Stamp("session-1","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1),target,taskId,displayId),target.uid,true,true,true);}
'''


class OpenUrlTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary=tempfile.TemporaryDirectory();cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory=Path(cls.temporary.name);sources=[]
        for path,source in STUBS.items():
            dest=cls.directory/path;dest.parent.mkdir(parents=True,exist_ok=True);dest.write_text(source);sources.append(str(dest))
        display=(JAVA/'AndroidInsideDisplay.java').read_text()
        codes=display[display.index('    private static final java.util.Set<String> FIXED_CODES'):display.index('    /** Carries a constructor-validated constant')]
        methods=block(display,'TaskObservation launch()')
        if 'TaskObservation launch(String initialUrl)' in display: methods+='\n'+block(display,'TaskObservation launch(String initialUrl)')
        fixture=cls.directory/'dev/loopy/desktop/AndroidInsideDisplay.java'
        fixture.parent.mkdir(parents=True,exist_ok=True)
        fixture.write_text(DISPLAY_PREFIX+codes+block(display,'static final class FixedFailure extends Exception')+'\n'
                           +block(display,'static void check(boolean allowed, String fixedCode)')+'\n'+methods+'\n}\n')
        sources.append(str(fixture))
        names=['AndroidInsideProtocol','AndroidInsideWire','AndroidInsideFrameCodec','AndroidInsideBrokerPolicy','AndroidInsideTargetGuard']
        names+=[name for name in ('AndroidInsideUri','AndroidInsideLaunchIntent') if (JAVA/(name+'.java')).is_file()]
        sources.extend(str(JAVA/(name+'.java')) for name in names)
        sources.append(str(ROOT/'tests/java/AndroidInsideOpenUrlTests.java'))
        result=subprocess.run([str(JDK/'javac'),'-encoding','UTF-8','--release','8','-d',str(cls.directory),*sources],capture_output=True,text=True,timeout=30)
        if result.returncode: raise AssertionError(result.stderr)
        vectors=json.loads((ROOT/'tests/fixtures/inside_browser_uri.json').read_text())
        cls.vector_file=cls.directory/'public-vectors.tsv'
        cls.vector_file.write_text(''.join(row['id']+'\t'+str(row['valid']).lower()+'\t'+base64.b64encode(row['uri'].encode('utf-8')).decode()+'\n' for row in vectors))

    def exercise(self,case):
        result=subprocess.run([str(JDK/'java'),'-cp',str(self.directory),'dev.loopy.desktop.AndroidInsideOpenUrlTests',case,str(self.vector_file)],capture_output=True,text=True,timeout=15)
        self.assertEqual(result.returncode,0,result.stderr)
    def test_real_protocol_action12_roundtrip_and_legacy_bytes(self):self.exercise('wire')
    def test_real_uri_validator_shared_public_vectors_and_byte_bounds(self):self.exercise('uri')
    def test_real_display_launch_uses_fixed_view_intent_and_owned_display(self):self.exercise('launch')
    def test_actual_launch_rechecks_pm_prior_tasks_and_generic_url_refusal(self):self.exercise('guards')
    def test_real_broker_open_url_uses_normal_admission_and_claim(self):self.exercise('policy')


if __name__=='__main__':unittest.main()
