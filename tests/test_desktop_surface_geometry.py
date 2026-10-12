"""Compile real Surface/Chrome; Android doubles expose ordered layout/buffer boundaries.

These tests establish Java callback behavior, not Android BufferQueue/device recovery.
ROOT executes the JDK. No JNI library is loaded by this harness.
"""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))

STUBS = {
    "android/content/Context.java": """package android.content;
import java.io.File;
public class Context {
 public final android.view.inputmethod.InputMethodManager ime=new android.view.inputmethod.InputMethodManager();
 public File getFilesDir(){return new File(System.getProperty("surface.test.directory"));}
 public SharedPreferences getSharedPreferences(String name,int mode){return new SharedPreferences();}
 public <T> T getSystemService(Class<T> type){return type.cast(ime);}
}""",
    "android/content/SharedPreferences.java": """package android.content;
public class SharedPreferences {
 public boolean getBoolean(String name,boolean fallback){return fallback;}
 public Editor edit(){return new Editor();}
 public static class Editor { public Editor putBoolean(String key,boolean value){return this;} public void apply(){} }
}""",
    "android/os/Build.java": """package android.os;
public class Build { public static class VERSION { public static int SDK_INT=36; } }""",
    "android/graphics/Rect.java": """package android.graphics;
public class Rect {
 public int left,top,right,bottom;
 public Rect(int w,int h){right=w;bottom=h;}
 public int width(){return right-left;} public int height(){return bottom-top;}
}""",
    "android/view/View.java": """package android.view;
import android.content.Context; import java.util.ArrayList;
public class View {
 public static final int VISIBLE=0,GONE=8,SYSTEM_UI_FLAG_FULLSCREEN=4,SYSTEM_UI_FLAG_HIDE_NAVIGATION=2,
  SYSTEM_UI_FLAG_IMMERSIVE_STICKY=4096,SYSTEM_UI_FLAG_VISIBLE=0;
 protected int width,height; private final Context context; private boolean focus=true,windowFocus=true,capture;
 public int insetRequests,layoutRequests,visibility=VISIBLE; public View root=this;
 public final ArrayList<Runnable> queued=new ArrayList<>();
 public View(Context context){this.context=context;} public Context getContext(){return context;}
 public int getWidth(){return width;} public int getHeight(){return height;}
 public boolean hasFocus(){return focus;} public boolean hasWindowFocus(){return windowFocus;}
 public boolean isAttachedToWindow(){return true;} public boolean isShown(){return visibility==VISIBLE;}
 public void setFocusable(boolean value){} public void setFocusableInTouchMode(boolean value){}
 public void setContentDescription(String value){} public void requestUnbufferedDispatch(int sources){}
 public boolean requestFocus(){focus=true;return true;} public void setVisibility(int value){visibility=value;}
 public void setSystemUiVisibility(int value){} public void setPointerIcon(PointerIcon value){}
 public View getRootView(){return root;} public void requestApplyInsets(){root.insetRequests++;}
 public void requestLayout(){layoutRequests++;} public boolean isLayoutRequested(){return false;}
 public boolean post(Runnable action){queued.add(action);return true;}
 public void postOnAnimation(Runnable action){queued.add(action);}
 public boolean removeCallbacks(Runnable action){return queued.removeIf(item->item==action);}
 public void fixtureDrain(){int count=0;while(!queued.isEmpty()){if(++count>20)throw new AssertionError("unbounded geometry work");queued.remove(0).run();}}
 public void fixtureLayout(int w,int h){int oldW=width,oldH=height;width=w;height=h;onSizeChanged(w,h,oldW,oldH);}
 protected void onSizeChanged(int w,int h,int oldW,int oldH){}
 protected void onFocusChanged(boolean gain,int direction,android.graphics.Rect old){}
 public void onWindowFocusChanged(boolean value){windowFocus=value;}
 protected void onAttachedToWindow(){} protected void onDetachedFromWindow(){}
 public boolean hasPointerCapture(){return capture;} public void requestPointerCapture(){capture=true;}
 public void releasePointerCapture(){capture=false;} public void onPointerCaptureChange(boolean value){capture=value;}
 public boolean onKeyDown(int code,KeyEvent event){return false;} public boolean onKeyUp(int code,KeyEvent event){return false;}
 public boolean onKeyPreIme(int code,KeyEvent event){return false;} public boolean onTouchEvent(MotionEvent event){return false;}
 public boolean onGenericMotionEvent(MotionEvent event){return false;} public boolean onCapturedPointerEvent(MotionEvent event){return false;}
 public boolean onCheckIsTextEditor(){return false;}
 public android.view.inputmethod.InputConnection onCreateInputConnection(android.view.inputmethod.EditorInfo info){return null;}
}""",
    "android/view/Surface.java": """package android.view;
public class Surface { public boolean valid=true; public int width,height; public boolean isValid(){return valid;} }""",
    "android/view/SurfaceHolder.java": """package android.view;
public interface SurfaceHolder {
 interface Callback {void surfaceCreated(SurfaceHolder h);void surfaceChanged(SurfaceHolder h,int format,int w,int height);void surfaceDestroyed(SurfaceHolder h);}
 void addCallback(Callback callback); void setFixedSize(int w,int h); Surface getSurface(); android.graphics.Rect getSurfaceFrame();
}""",
    "android/view/SurfaceView.java": """package android.view;
import android.content.Context;
public class SurfaceView extends View {
 public final Holder fixtureHolder=new Holder(); public SurfaceView(Context context){super(context);}
 public SurfaceHolder getHolder(){return fixtureHolder;}
 public static class Holder implements SurfaceHolder {
  public Surface surface=new Surface(); public Callback callback;
  public int requestedW,requestedH,fixedRequests; private android.graphics.Rect frame=new android.graphics.Rect(0,0);
  public void addCallback(Callback value){callback=value;}
  public void setFixedSize(int w,int h){requestedW=w;requestedH=h;fixedRequests++;}
  public Surface getSurface(){return surface;} public android.graphics.Rect getSurfaceFrame(){return frame;}
  public void deliver(int w,int h){frame=new android.graphics.Rect(w,h);surface.width=w;surface.height=h;callback.surfaceChanged(this,1,w,h);}
  public void destroy(){surface.valid=false;callback.surfaceDestroyed(this);}
  public void recreate(int w,int h){surface=new Surface();frame=new android.graphics.Rect(w,h);surface.width=w;surface.height=h;callback.surfaceCreated(this);callback.surfaceChanged(this,1,w,h);}
 }
}""",
    "android/view/KeyEvent.java": """package android.view;
public class KeyEvent {public static final int ACTION_DOWN=0,ACTION_UP=1;public KeyEvent(int action,int code){} }""",
    "android/view/MotionEvent.java": "package android.view; public class MotionEvent {}",
    "android/view/InputDevice.java": """package android.view;
public class InputDevice {public static final int SOURCE_CLASS_POINTER=2,SOURCE_CLASS_TRACKBALL=4,SOURCE_CLASS_POSITION=8;}""",
    "android/view/PointerIcon.java": """package android.view;
public class PointerIcon {public static final int TYPE_NULL=0,TYPE_DEFAULT=1000;
public static PointerIcon getSystemIcon(android.content.Context context,int type){return new PointerIcon();}}""",
    "android/view/WindowInsets.java": """package android.view;
public class WindowInsets {public static class Type {public static int systemBars(){return 3;}}}""",
    "android/view/WindowInsetsController.java": """package android.view;
public class WindowInsetsController {public static final int BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE=2;
public int hideCalls,showCalls;public void setSystemBarsBehavior(int value){}public void hide(int types){if(types!=3)throw new AssertionError("non-bars hide");hideCalls++;}public void show(int types){showCalls++;}}""",
    "android/view/Window.java": """package android.view;
public class Window {public final View decor;public final WindowInsetsController insets=new WindowInsetsController();
public Window(android.content.Context context){decor=new View(context);}public View getDecorView(){return decor;}
public WindowInsetsController getInsetsController(){return insets;}}""",
    "android/app/Activity.java": """package android.app;
public class Activity extends android.content.Context {public final android.view.Window window=new android.view.Window(this);
public android.view.Window getWindow(){return window;}}""",
    "android/view/inputmethod/InputMethodManager.java": """package android.view.inputmethod;
public class InputMethodManager {public int restarts,hides;public void restartInput(android.view.View view){restarts++;}
public boolean hideSoftInputFromWindow(Object token,int flags){hides++;return true;}}""",
    "android/view/inputmethod/EditorInfo.java": """package android.view.inputmethod;
public class EditorInfo {public static final int IME_FLAG_NO_EXTRACT_UI=1,IME_FLAG_NO_FULLSCREEN=2;
public int inputType,imeOptions,initialSelStart,initialSelEnd;}""",
    "android/view/inputmethod/InputConnection.java": "package android.view.inputmethod; public interface InputConnection {}",
    "android/text/InputType.java": """package android.text;
public class InputType {public static final int TYPE_CLASS_TEXT=1,TYPE_TEXT_FLAG_MULTI_LINE=2,TYPE_TEXT_FLAG_NO_SUGGESTIONS=4;}""",
    "dev/loopy/desktop/TerminalInput.java": """package dev.loopy.desktop;
public class TerminalInput {public int viewW,viewH,bufferW,bufferH,viewportCalls;
void viewport(int w,int h,int bw,int bh){viewW=w;viewH=h;bufferW=bw;bufferH=bh;viewportCalls++;}
void release(){} void releaseDevice(int id){} void releasePointer(){} void setPointerCaptured(boolean value){}
boolean key(android.view.KeyEvent value){return false;}boolean touch(android.view.MotionEvent value){return false;}
boolean motion(android.view.MotionEvent value){return false;}boolean advanceGestureMomentum(){return false;}}""",
    "dev/loopy/desktop/DesktopSessionService.java": """package dev.loopy.desktop;
public class DesktopSessionService {public long token;public int attaches,detaches,lastW,lastH;
public long attach(android.view.Surface surface,int w,int h){if(!surface.isValid())throw new AssertionError("invalid attach");attaches++;lastW=w;lastH=h;return token=attaches;}
public void detach(long value){if(value!=0&&value==token){detaches++;token=0;}}
public boolean attachmentActive(long value){return value!=0&&value==token;}}""",
    "dev/loopy/desktop/DesktopRefresh.java": """package dev.loopy.desktop;
final class DesktopRefresh {DesktopRefresh(DesktopSurface surface){}void apply(){}void start(){}void stop(){}}""",
    "dev/loopy/desktop/NativeBridge.java": """package dev.loopy.desktop;
final class NativeBridge {static boolean start(android.view.Surface surface,String path){return true;}
static void stop(){}static long surfaceToken(){return 1;}static void setRefreshRate(long token,int rate){}
static String diagnostics(){return "running:";}}""",
    "dev/loopy/desktop/ImeKeyRouter.java": """package dev.loopy.desktop;
final class ImeKeyRouter {ImeKeyRouter(java.util.function.IntPredicate sink){}void release(){}
boolean route(android.view.KeyEvent event,java.util.function.Predicate<android.view.KeyEvent> sink){return sink.test(event);}}""",
    "dev/loopy/desktop/DesktopInputConnection.java": """package dev.loopy.desktop;
final class DesktopInputConnection implements android.view.inputmethod.InputConnection {DesktopInputConnection(DesktopSurface surface){}void cancel(){}}""",
    "dev/loopy/desktop/InputPriorityService.java": "package dev.loopy.desktop; final class InputPriorityService {static void refreshSources(){}}",
    "dev/loopy/desktop/MainActivity.java": "package dev.loopy.desktop; public class MainActivity extends android.app.Activity {void refreshInputPriority(){}}",
}


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class DesktopSurfaceGeometryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-real-surface-")
        cls.output = Path(cls.temporary.name)
        stubs = []
        for name, text in STUBS.items():
            path = cls.output / "src" / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
            stubs.append(path)
        sources = stubs + [ROOT / "android/src/dev/loopy/desktop" / name for name in (
            "DesktopSurface.java", "DesktopChrome.java", "DesktopViewportPolicy.java",
            "DesktopLifecyclePolicy.java", "InputOwnershipPolicy.java")]
        geometry = ROOT / "android/src/dev/loopy/desktop/DesktopGeometry.java"
        if geometry.is_file():
            sources.append(geometry)
        sources.append(ROOT / "tests/java/DesktopSurfaceGeometryTests.java")
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.output),
                                 *map(str, sources)], capture_output=True, text=True, timeout=30)
        if result.returncode:
            cls.temporary.cleanup()
            raise AssertionError("real Surface harness compilation failed:\n" + result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temporary.cleanup()

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-Dsurface.test.directory=" + str(self.output),
                                 "-cp", str(self.output), "dev.loopy.desktop.DesktopSurfaceGeometryTests", case],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_same_fit_view_change_updates_input_coordinates(self): self.execute("same-fit")
    def test_late_holder_callback_does_not_replace_current_view_geometry(self): self.execute("late-holder")
    def test_unsettled_or_invalid_holder_never_attaches(self): self.execute("attach-fence")
    def test_resume_sync_is_coalesced_and_retired_callback_cannot_reattach(self): self.execute("resume-retire")
    def test_same_size_surface_recreation_uses_new_attachment(self): self.execute("recreate")
    def test_focus_restore_reapplies_insets_without_hiding_ime(self): self.execute("chrome-insets")
    def test_rotation_and_ime_extent_require_actual_matching_buffer(self): self.execute("rotation-ime")
    def test_geometry_callbacks_cannot_clear_explicit_presentation_failure(self): self.execute("failure-latch")


if __name__ == "__main__":
    unittest.main()
