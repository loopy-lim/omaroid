"""Compile the real SurfacePixels helper against scripted Android PixelCopy boundaries."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))

STUBS = {
    "android/os/SystemClock.java": """
package android.os;
public final class SystemClock {
    public static long now;
    public static long elapsedRealtime() { return now; }
    public static long uptimeMillis() { return now; }
    public static void sleep(long millis) {
        if (millis <= 0) throw new AssertionError("retry must yield for a positive duration");
        now += millis;
        if (now > 20000) throw new AssertionError("PixelCopy retry exceeded bounded fake time");
    }
}
""",
    "android/os/Looper.java": """
package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
""",
    "android/os/Handler.java": """
package android.os;
public final class Handler {
    public Handler(Looper looper) { }
}
""",
    "android/view/Surface.java": """
package android.view;
public final class Surface { }
""",
    "android/graphics/Bitmap.java": """
package android.graphics;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
public final class Bitmap {
    public enum Config { ARGB_8888 }
    public enum CompressFormat { PNG }
    public static final List<Bitmap> created = new ArrayList<>();
    public static int recycled;
    public boolean disposed;
    public int color = 0xffccccdd;
    private final int width, height;
    private Bitmap(int width, int height) { this.width = width; this.height = height; }
    public static Bitmap createBitmap(int width, int height, Config config) {
        Bitmap bitmap = new Bitmap(width, height); created.add(bitmap); return bitmap;
    }
    public int getWidth() { return width; }
    public int getHeight() { return height; }
    public int getPixel(int x, int y) {
        if (disposed) throw new AssertionError("successful bitmap was recycled before pixel access");
        if (x < 0 || x >= width || y < 0 || y >= height) throw new AssertionError("invalid sample coordinates");
        return color;
    }
    public void recycle() { if (!disposed) { disposed = true; recycled++; } }
    public boolean compress(CompressFormat format, int quality, OutputStream output) { return !disposed; }
}
""",
    "android/view/PixelCopy.java": """
package android.view;
import android.graphics.Bitmap;
import android.os.Handler;
public final class PixelCopy {
    public static final int SUCCESS = 0, ERROR_UNKNOWN = 1, ERROR_TIMEOUT = 2,
        ERROR_SOURCE_NO_DATA = 3, ERROR_SOURCE_INVALID = 4, ERROR_DESTINATION_INVALID = 5;
    public static int[] script;
    public static int requests;
    public interface OnPixelCopyFinishedListener { void onPixelCopyFinished(int result); }
    public static void request(Surface source, Bitmap target, OnPixelCopyFinishedListener listener, Handler handler) {
        if (target.disposed) throw new AssertionError("PixelCopy received a recycled bitmap");
        int code = script[Math.min(requests, script.length - 1)]; requests++;
        if (code == SUCCESS) target.color = 0xff2468ac;
        listener.onPixelCopyFinished(code);
    }
}
""",
    "dev/loopy/desktop/DesktopSurface.java": """
package dev.loopy.desktop;
import android.view.Surface;
public final class DesktopSurface {
    public int getWidth() { return 24; }
    public int getHeight() { return 24; }
    public Holder getHolder() { return new Holder(); }
    public static final class Holder {
        public Surface getSurface() { return new Surface(); }
    }
}
""",
    "dev/loopy/desktop/NativeBridge.java": """
package dev.loopy.desktop;
public final class NativeBridge {
    public static long frameCount() { return 1; }
    public static String diagnostics() { return "running: output=attached renderer=gles"; }
}
""",
}

HARNESS = """
package dev.loopy.desktop;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.PixelCopy;
public final class SurfacePixelsContract {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("initial-buffer")) {
            reset(3, 3, 0);
            int pixel = SurfacePixels.pixel(new DesktopSurface(), 12, 12);
            require(pixel == 0xff2468ac, "copy did not return actual pixels from the successful request");
            require(PixelCopy.requests == 3, "initial buffer wait did not retry exactly the two transient results");
            require(Bitmap.created.size() == 3 && Bitmap.recycled == 3,
                "failed attempts or the successfully sampled bitmap leaked");
        } else if (args[0].equals("fatal")) {
            for (int code : new int[]{1, 2, 4, 5}) {
                reset(code, 0);
                Throwable failure = failure();
                require(failure.getMessage().contains(Integer.toString(code)), "fatal failure omitted PixelCopy result");
                require(PixelCopy.requests == 1 && SystemClock.now == 0, "fatal result retried instead of failing immediately");
                require(Bitmap.created.size() == 1 && Bitmap.recycled == 1, "fatal result leaked its bitmap");
            }
        } else if (args[0].equals("no-buffer")) {
            reset(3);
            Throwable failure = failure();
            require(failure.getMessage().contains("3"), "buffer wait failure omitted its last result");
            require(PixelCopy.requests > 1, "initial no-data result failed before waiting for a buffer");
            require(SystemClock.now >= 6000 && SystemClock.now <= 10000, "buffer wait was not bounded to the six-second window: " + SystemClock.now);
            require(Bitmap.created.size() == Bitmap.recycled, "exhausted buffer wait leaked failed bitmaps");
        } else throw new AssertionError("unknown contract case: " + args[0]);
        System.out.println("PASS SurfacePixels " + args[0]);
    }
    private static void reset(int... codes) {
        SystemClock.now = 0; PixelCopy.requests = 0; PixelCopy.script = codes;
        Bitmap.created.clear(); Bitmap.recycled = 0;
    }
    private static Throwable failure() throws Exception {
        try { SurfacePixels.pixel(new DesktopSurface(), 12, 12); }
        catch (AssertionError | Exception expected) { return expected; }
        throw new AssertionError("PixelCopy failure was accepted as a successful pixel sample");
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
"""


@unittest.skipUnless((JDK / "bin/javac").is_file() and (JDK / "bin/java").is_file(), "host JDK required")
class SurfacePixelsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.workspace = tempfile.TemporaryDirectory(prefix="loopy-surface-pixels-")
        cls.addClassCleanup(cls.workspace.cleanup)
        cls.output = Path(cls.workspace.name)
        sources = []
        for name, source in {**STUBS, "dev/loopy/desktop/SurfacePixelsContract.java": HARNESS}.items():
            path = cls.output / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(source, encoding="utf-8")
            sources.append(path)
        sources.append(ROOT / "android/test/dev/loopy/desktop/SurfacePixels.java")
        compiled = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(cls.output), *map(str, sources)],
                                  text=True, capture_output=True, timeout=30)
        if compiled.returncode != 0:
            raise AssertionError(compiled.stdout + compiled.stderr)

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.output), "dev.loopy.desktop.SurfacePixelsContract", case],
                                text=True, capture_output=True, timeout=5)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_waits_for_initial_buffer_and_recycles_failed_attempts(self):
        self.execute("initial-buffer")

    def test_fatal_results_fail_without_retry_and_recycle_bitmap(self):
        self.execute("fatal")

    def test_missing_initial_buffer_expires_with_no_bitmap_leaks(self):
        self.execute("no-buffer")


if __name__ == "__main__":
    unittest.main()
