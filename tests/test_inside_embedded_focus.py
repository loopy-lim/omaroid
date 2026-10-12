"""Real Focus listener->record->focused chain with bounded metadata/Binder test doubles.

No SurfaceFlinger registration or physical device behavior is claimed by this harness.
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
        raise AssertionError('ambiguous real metadata seam: ' + signature)
    start = source.index(signature); at = source.index('{', start); end = at + 1; depth = 1
    while depth and end < len(source):
        depth += (source[end] == '{') - (source[end] == '}'); end += 1
    if depth:
        raise AssertionError('unterminated real metadata seam')
    return source[start:end]


STUBS = {
    'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
    'android/os/Bundle.java': 'package android.os; public class Bundle { public void putInt(String key,int value){} }',
    'android/os/Process.java': 'package android.os; public final class Process { public static int myUid(){return 2000;} }',
    'android/os/InputConfig.java': 'package android.os; public final class InputConfig { public static final int NOT_VISIBLE=2,NOT_FOCUSABLE=4,NO_INPUT_CHANNEL=1,DISABLE_USER_ACTIVITY=2048; }',
    'android/util/Pair.java': 'package android.util; public class Pair<A,B> { public final A first; public final B second; public Pair(A a,B b){first=a;second=b;} }',
    'android/view/IWindowSession.java': 'package android.view; public interface IWindowSession { public static class Stub { private static final int TRANSACTION_getWindowId=24; } }',
    'android/view/IWindowId.java': 'package android.view; public interface IWindowId { public static class Stub { private static final int TRANSACTION_isFocused=3; } }',
    'android/view/InputWindowHandle.java': '''package android.view;
import android.os.IBinder;
public class InputWindowHandle {
 public int displayId,ownerUid,ownerPid,layoutParamsType,inputConfig;
 public IBinder windowToken; public int tokenReads; public boolean forbidTokenRead;
 public IBinder getWindowToken(){tokenReads++;if(forbidTokenRead)throw new AssertionError("foreign-display token inspected");return windowToken;}
}''',
    'android/window/WindowInfosListener.java': '''package android.window;
import android.view.InputWindowHandle; import android.util.Pair;
public abstract class WindowInfosListener {
 public static WindowInfosListener current;
 public static final class Size { private final int w,h; public Size(int w,int h){this.w=w;this.h=h;} public int getWidth(){return w;} public int getHeight(){return h;} }
 public static final class DisplayInfo { public final int mDisplayId; public final Size mLogicalSize; public DisplayInfo(int id,int w,int h){mDisplayId=id;mLogicalSize=new Size(w,h);} }
 public Pair<InputWindowHandle[],DisplayInfo[]> register(){current=this;return new Pair<>(new InputWindowHandle[0],new DisplayInfo[0]);}
 public void unregister(){if(current==this)current=null;}
 public abstract void onWindowInfosChanged(InputWindowHandle[] windows,DisplayInfo[] displays);
 public static void emit(InputWindowHandle[] rows,int display,int w,int h){current.onWindowInfosChanged(rows,new DisplayInfo[]{new DisplayInfo(display,w,h)});}
}''',
    'dev/loopy/desktop/AndroidInsideProtocol.java': '''package dev.loopy.desktop;
final class AndroidInsideProtocol { static final class Geometry { final long epoch; final int width,height; Geometry(long e,int w,int h){epoch=e;width=w;height=h;} } }''',
}


class EmbeddedFocusTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        sources = []
        for path, source in STUBS.items():
            target = cls.directory / path; target.parent.mkdir(parents=True, exist_ok=True)
            target.write_text(source); sources.append(str(target))
        display = (JAVA / 'AndroidInsideDisplay.java').read_text()
        codes = display[display.index('    private static final java.util.Set<String> FIXED_CODES'):
                        display.index('    /** Carries a constructor-validated constant')]
        target = cls.directory / 'dev/loopy/desktop/AndroidInsideDisplay.java'
        target.write_text('package dev.loopy.desktop;\nfinal class AndroidInsideDisplay {\n' + codes
                          + block(display, 'static final class FixedFailure extends Exception') + '\n'
                          + block(display, 'static void check(boolean allowed, String fixedCode)') + '\n}\n')
        sources.extend((str(target), str(JAVA / 'AndroidInsideFocus.java'),
                        str(ROOT / 'tests/java/AndroidInsideEmbeddedFocusTests.java')))
        result = subprocess.run([str(JDK / 'javac'), '--release', '8', '-d', str(cls.directory), *sources],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'), '-cp', str(self.directory),
                                 'dev.loopy.desktop.AndroidInsideEmbeddedFocusTests', case],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_actual_main_and_owned_secondary_surface_query_only_main(self): self.exercise('main')
    def test_secondary_alone_never_proves_focus(self): self.exercise('alone')
    def test_unfocused_main_is_not_promoted_by_secondary(self): self.exercise('unfocused')
    def test_foreign_uid_and_invalid_owner_token_keep_refusals(self): self.exercise('identity')
    def test_unexpected_type_config_and_duplicate_token_keep_refusals(self): self.exercise('shape')
    def test_filter_normal_popup_and_all_active_row_bound_remain(self): self.exercise('legacy')
    def test_changed_foreign_snapshot_during_real_focus_query_refuses(self): self.exercise('race')


if __name__ == '__main__': unittest.main()
