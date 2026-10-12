"""Run the real controller worker across native cleanup failure, retry, and restart."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
CONTROLLER = ROOT / "android/src/dev/loopy/desktop/TerminalController.java"

STUBS = {
    "dev/loopy/desktop/PreparedDesktop.java": """package dev.loopy.desktop;
import android.content.Context;
final class PreparedDesktop implements AutoCloseable {
 final RuntimeSession session; final DisplayProfile profile; final String token;
 private PreparedDesktop(Context c,DisplayProfile p){session=new RuntimeSession(c);profile=p;token=p.isDesktop()?java.util.UUID.randomUUID().toString():\"\";}
 static PreparedDesktop prepare(Context c,DisplayProfile p){return new PreparedDesktop(c,p);}
 RuntimeResult runPersistent(NativeGraphicsServer graphics){return session.runPersistent(profile.command);}
 public void close(){session.close();}
}
""",
    "android/content/Context.java": """package android.content;
public final class Context { public Context getApplicationContext() { return this; } }
""",
    "android/os/Looper.java": """package android.os;
public final class Looper {
    private static final Looper MAIN = new Looper();
    public static Looper getMainLooper() { return MAIN; }
}
""",
    "android/os/Handler.java": """package android.os;
public final class Handler {
    public Handler(Looper looper) { }
    public boolean post(Runnable action) { action.run(); return true; }
    public boolean postDelayed(Runnable action, long delay) { return true; }
}
""",
    "dev/loopy/desktop/NativeBridge.java": """package dev.loopy.desktop;
public final class NativeBridge { public static long frameCount() { return 0; } }
""",
    "dev/loopy/desktop/RuntimeSession.java": """package dev.loopy.desktop;
import android.content.Context;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
public final class RuntimeSession implements AutoCloseable {
    static final AtomicInteger starts = new AtomicInteger();
    static volatile boolean blocking;
    static CountDownLatch entered = new CountDownLatch(1), released = new CountDownLatch(1);
    private boolean started;
    public RuntimeSession(Context context) { }
    public RuntimeResult runPersistent(List<String> command) {
        started = true;
        starts.incrementAndGet();
        if (blocking) {
            entered.countDown();
            try { released.await(); }
            catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
        return new RuntimeResult(0, "", "", false, false);
    }
    public void close() { if (blocking && started) released.countDown(); }
}
""",
    "dev/loopy/desktop/NativeGraphicsServer.java": """package dev.loopy.desktop;
import android.content.Context;
public final class NativeGraphicsServer implements AutoCloseable {
    static volatile boolean confirmed;
    public static NativeGraphicsServer start(Context context, String token) { return new NativeGraphicsServer(); }
    public String guestSocket() { return "/run/loopy/virgl-test.sock"; }
    public String status() { return "Native cleanup awaits confirmation"; }
    public boolean terminationConfirmed() { return confirmed; }
    public void close() { }
}
""",
}

HARNESS = r'''
package dev.loopy.desktop;
import android.content.Context;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

public final class TerminalGraphicsLifecycleTests {
    static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
    static boolean pending(TerminalController controller) throws Exception {
        try { return (Boolean) TerminalController.class.getMethod("cleanupPending").invoke(controller); }
        catch (NoSuchMethodException missing) {
            throw new AssertionError("controller must expose pending cleanup separately from running");
        }
    }
    public static void main(String[] ignored) throws Exception {
        NativeGraphicsServer.confirmed = false;
        CountDownLatch failedCleanup = new CountDownLatch(1), secondExited = new CountDownLatch(1);
        AtomicReference<String> failure = new AtomicReference<>();
        TerminalController controller = new TerminalController(new Context(), text -> {
            if (text.contains("종료 확인 오류")) { failure.set(text); failedCleanup.countDown(); }
            if (text.equals("데스크톱 종료")) secondExited.countDown();
        });
        try {
            controller.start(DisplayProfile.DESKTOP);
            check(failedCleanup.await(3, TimeUnit.SECONDS), "native cleanup failure must reach the listener");
            check(failure.get().contains("VirGL"), "cleanup failure must identify the native server");
            check(!controller.running(), "an exited guest must not remain running because native cleanup failed");
            check(pending(controller), "unconfirmed native ownership must remain available for cleanup retry");
            String firstToken = controller.desktopToken();
            check(!firstToken.isEmpty(), "failed natural cleanup must retain its session identity");

            CountDownLatch stillFailed = new CountDownLatch(1);
            controller.stopAsync(() -> { throw new AssertionError("unconfirmed cleanup action ran"); }, stillFailed::countDown);
            check(stillFailed.await(3, TimeUnit.SECONDS), "failed explicit cleanup must complete its callback");
            check(firstToken.equals(controller.desktopToken()), "failed explicit cleanup must retain the original token for retry");
            check(pending(controller), "failed explicit cleanup must retain native ownership");

            NativeGraphicsServer.confirmed = true;
            CountDownLatch retried = new CountDownLatch(1);
            AtomicBoolean cleaned = new AtomicBoolean();
            controller.stopAsync(() -> cleaned.set(true), retried::countDown);
            check(retried.await(3, TimeUnit.SECONDS), "explicit cleanup retry must complete");
            check(cleaned.get(), "confirmed cleanup must run the caller's cleanup action");
            check(!controller.running() && !pending(controller), "successful retry must release pending ownership");
            check(controller.desktopToken().isEmpty(), "confirmed cleanup retry must clear the ended session token");

            controller.start(DisplayProfile.DESKTOP);
            check(secondExited.await(3, TimeUnit.SECONDS), "a new session must start after confirmed cleanup");
            check(RuntimeSession.starts.get() == 2, "retry must permit a second guest execution");
            check(!controller.running() && !pending(controller), "the second completed session must leave no ownership");
            check(controller.desktopToken().isEmpty(), "confirmed natural exit must clear the completed session token");

            RuntimeSession.blocking = true;
            controller.start(DisplayProfile.DESKTOP);
            check(RuntimeSession.entered.await(3, TimeUnit.SECONDS), "normal stop needs a live owned guest");
            String liveToken = controller.desktopToken();
            check(!liveToken.isEmpty() && !liveToken.equals(firstToken), "new live session must have its own token");
            CountDownLatch stopped = new CountDownLatch(1);
            controller.stopAsync(() -> cleaned.set(true), stopped::countDown);
            check(stopped.await(3, TimeUnit.SECONDS), "normal explicit stop must finish without a second request");
            check(controller.desktopToken().isEmpty(), "confirmed explicit stop must clear its live session token");
            check(!controller.running() && !pending(controller), "normal explicit stop must release guest and native ownership");
        } finally {
            NativeGraphicsServer.confirmed = true;
            controller.close();
        }
    }
}
'''


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class TerminalGraphicsLifecycleTests(unittest.TestCase):
    def test_exited_guest_preserves_cleanup_retry_then_allows_next_session(self):
        with tempfile.TemporaryDirectory(prefix="loopy-controller-lifecycle-") as temporary:
            output = Path(temporary)
            sources = [CONTROLLER, ROOT / "android/src/dev/loopy/desktop/DisplayProfile.java",
                       ROOT / "android/src/dev/loopy/desktop/RuntimeResult.java"]
            for relative, contents in STUBS.items():
                path = output / relative
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(contents)
                sources.append(path)
            harness = output / "dev/loopy/desktop/TerminalGraphicsLifecycleTests.java"
            harness.write_text(HARNESS)
            sources.append(harness)
            compiled = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                                       "-Xlint:-options", "-d", str(output), *map(str, sources)],
                                      text=True, capture_output=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            executed = subprocess.run([str(JDK / "bin/java"), "-cp", str(output),
                                       "dev.loopy.desktop.TerminalGraphicsLifecycleTests"],
                                      text=True, capture_output=True, timeout=10)
            self.assertEqual(executed.returncode, 0, executed.stdout + executed.stderr)


if __name__ == "__main__": unittest.main()
