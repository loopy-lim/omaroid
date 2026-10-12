"""Execute fallback policy; opening Android settings and granting permissions stays outside host tests."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
SDK = Path(os.environ.get("ANDROID_SDK_ROOT") or os.environ.get("ANDROID_HOME")
           or Path.home() / "Library/Android/sdk")
ANDROID_JAR = SDK / "platforms/android-36/android.jar"

HARNESS = r'''
package dev.loopy.desktop;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

public final class AlternativesPolicyTests {
    static Class<?> policy;
    static Object call(String name, Class<?>[] types, Object... values) throws Exception {
        Method method = policy.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, values);
    }
    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    static boolean attempt(Runnable first, Runnable fallback) throws Exception {
        return (Boolean) call("attempt", new Class<?>[]{Runnable.class, Runnable.class}, first, fallback);
    }
    public static void main(String[] args) throws Exception {
        try { policy = Class.forName("dev.loopy.desktop.DesktopAlternatives$Policy"); }
        catch (ClassNotFoundException missing) { throw new AssertionError("Alternative recovery policy is not available"); }
        if (args[0].equals("connection")) {
            Class<?>[] booleans = {boolean.class, boolean.class};
            check(call("accessibility", booleans, false, false).toString().equals("OFF"), "disabled service is off");
            check(call("accessibility", booleans, true, false).toString().equals("WAITING"), "configured service is not connected");
            check(call("accessibility", booleans, true, true).toString().equals("CONNECTED"), "live connection is available");
            check(call("accessibility", booleans, false, true).toString().equals("CONNECTED"), "live signal survives a failed settings read");
        } else if (args[0].equals("fallback")) {
            AtomicInteger first = new AtomicInteger(), fallback = new AtomicInteger();
            check(attempt(first::incrementAndGet, fallback::incrementAndGet), "primary settings opened");
            check(first.get() == 1 && fallback.get() == 0, "successful primary must not launch another screen");
            check(attempt(() -> { first.incrementAndGet(); throw new SecurityException("OEM setting unavailable"); },
                          fallback::incrementAndGet), "public fallback opened");
            check(first.get() == 2 && fallback.get() == 1, "failed primary must use fallback exactly once");
        } else if (args[0].equals("unavailable")) {
            AtomicInteger calls = new AtomicInteger();
            Runnable blocked = () -> { calls.incrementAndGet(); throw new IllegalStateException("No matching settings"); };
            check(!attempt(blocked, blocked), "both failures must return unavailable without escaping into the session");
            check(calls.get() == 2, "do not retry unavailable settings indefinitely");
        } else throw new AssertionError("Unknown case");
    }
}
'''


@unittest.skipUnless((JDK / "bin/javac").is_file() and ANDROID_JAR.is_file(), "host JDK and Android SDK required")
class DesktopAlternativesTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(prefix="loopy-alternative-policy-")
        cls.addClassCleanup(cls.temporary.cleanup)
        cls.output = Path(cls.temporary.name)
        harness = cls.output / "AlternativesPolicyTests.java"
        harness.write_text(HARNESS)
        sources = sorted((ROOT / "android/src").rglob("*.java"))
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-source", "8", "-target", "8",
                                 "-Xlint:-options", "-cp", str(ANDROID_JAR), "-d", str(cls.output),
                                 *map(str, sources), str(harness)], text=True, capture_output=True, timeout=45)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def execute(self, case):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", str(self.output),
                                 "dev.loopy.desktop.AlternativesPolicyTests", case],
                                text=True, capture_output=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_configured_service_is_not_a_live_connection(self):
        self.execute("connection")

    def test_settings_failure_uses_fallback_once_without_hiding_success(self):
        self.execute("fallback")

    def test_unavailable_settings_return_failure_instead_of_throwing(self):
        self.execute("unavailable")


if __name__ == "__main__":
    unittest.main()
