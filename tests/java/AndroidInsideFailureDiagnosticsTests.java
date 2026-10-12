package dev.loopy.desktop;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;

/** Source-only host seam: real check failures retain fixed reasons without private exception text. */
public final class AndroidInsideFailureDiagnosticsTests {
    private static int assertions;
    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("diagnostic-mismatch"); assertions++;
    }
    private static AndroidInsideDisplay.FixedFailure actualCheck() throws Exception {
        try { AndroidInsideDisplay.check(false, "inside-focus-timeout"); }
        catch (AndroidInsideDisplay.FixedFailure expected) { assertions++; return expected; }
        throw new AssertionError("fixed-check-missing");
    }
    public static void main(String[] args) throws Exception {
        AndroidInsideDisplay.check(true, "inside-focus-timeout"); assertions++;
        AndroidInsideDisplay.FixedFailure fixed = actualCheck();
        equal("inside-focus-timeout", AndroidInsideShell.failureCode(fixed));
        equal("inside-focus-timeout", AndroidInsideShell.failureCode(new InvocationTargetException(fixed)));
        equal("inside-focus-timeout", AndroidInsideShell.failureCode(new IOException("private-path", new InvocationTargetException(fixed))));
        boolean refused = false;
        try { new AndroidInsideDisplay.FixedFailure("inside-private-user-value"); }
        catch (IllegalArgumentException expected) { refused = true; }
        if (!refused) throw new AssertionError("unlisted-code"); assertions++;
        equal("platform-security-denied", AndroidInsideShell.failureCode(new SecurityException("private-account")));
        equal("platform-security-denied", AndroidInsideShell.failureCode(new InvocationTargetException(new SecurityException("private-account"))));
        equal("platform-illegal-state", AndroidInsideShell.failureCode(new IllegalStateException("private-pixel")));
        equal("platform-argument", AndroidInsideShell.failureCode(new IllegalArgumentException("private-component")));
        equal("platform-reflection-unavailable", AndroidInsideShell.failureCode(new NoSuchMethodException("private-method")));
        equal("platform-io", AndroidInsideShell.failureCode(new IOException("private-data")));
        equal("platform-exception", AndroidInsideShell.failureCode(new Exception("inside-focus-timeout")));
        equal("platform-exception", AndroidInsideShell.failureCode(new RuntimeException("inside-focus-timeout", fixed)));
        equal("LOOPY_INSIDE_FAILURE stage=FOCUS_ON reason=inside-focus-timeout sequence=4",
            AndroidInsideShell.failureLine(AndroidInsideShell.Stage.FOCUS_ON, fixed, 4));
        equal("LOOPY_INSIDE_FAILURE stage=FOCUS_OFF reason=platform-security-denied sequence=0",
            AndroidInsideShell.failureLine(AndroidInsideShell.Stage.FOCUS_OFF, new SecurityException("private"), -1));
        Throwable deep = fixed;
        for (int at = 0; at < 10; at++) deep = new IOException("private", deep);
        equal("platform-cause-depth", AndroidInsideShell.failureCode(deep));
        System.out.println("AndroidInsideFailureDiagnosticsTests " + assertions + " assertions");
    }
}
