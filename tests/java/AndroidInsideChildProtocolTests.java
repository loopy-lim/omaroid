package dev.loopy.desktop;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Pure stdout/control-lifetime contract. Never starts or signals a process. */
public final class AndroidInsideChildProtocolTests {
    private static int assertions;
    private interface Attempt { void run(); }
    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("inside-child-contract"); assertions++;
    }
    private static void refused(Attempt action) {
        try { action.run(); } catch (AndroidInsideChildProtocol.Refused expected) {
            require("inside-child-protocol".equals(expected.getMessage())); return;
        }
        throw new AssertionError("inside-child-refusal-missing");
    }
    private static AndroidInsideChildProtocol.Line line(String value) {
        return AndroidInsideChildProtocol.parse(value.getBytes(StandardCharsets.US_ASCII));
    }
    private static AndroidInsideChildProtocol.Tracker live() {
        AndroidInsideChildProtocol.Tracker value = new AndroidInsideChildProtocol.Tracker(17);
        value.spawned(201, 9001); value.ready(line("READY\t201\t9001\t17\n"), true);
        require(value.state() == AndroidInsideChildProtocol.State.READY);
        require(!value.cleanup()); require(!value.mayStartReplacement()); return value;
    }
    public static void main(String[] args) {
        AndroidInsideChildProtocol.Line ready = line("READY\t201\t9001\t17\n");
        require(ready.kind == AndroidInsideChildProtocol.Kind.READY && ready.pid == 201
            && ready.birth == 9001 && ready.generation == 17 && !ready.cleanup);
        AndroidInsideChildProtocol.Line complete = line("STOPPED\ttrue\t17\n");
        require(complete.kind == AndroidInsideChildProtocol.Kind.STOPPED && complete.pid == 0
            && complete.birth == 0 && complete.generation == 17 && complete.cleanup);
        require(!line("STOPPED\tfalse\t17\n").cleanup);
        require(line("READY\t2147483647\t9223372036854775807\t9223372036854775807\n").pid == Integer.MAX_VALUE);
        for (String invalid : Arrays.asList("", "READY\t201\t9001\t17", "READY\t201\t9001\t17\r\n",
                "READY\t201\t9001\t17\n\n", "READY 201 9001 17\n", "READY\t201\t9001\t17\textra\n",
                "READY\t0\t9001\t17\n", "READY\t-1\t9001\t17\n", "READY\t0201\t9001\t17\n",
                "READY\t2147483648\t9001\t17\n", "READY\t201\t0\t17\n", "READY\t201\t09001\t17\n",
                "READY\t201\t9223372036854775808\t17\n", "READY\t201\t9001\t0\n",
                "STOPPED\tTRUE\t17\n", "STOPPED\t1\t17\n", "STOPPED\ttrue\t017\n",
                "STOPPED\ttrue\t17\textra\n", "STOPPED\ttrue\t17\nREADY\t201\t9001\t17\n",
                "ERROR\tprivate-platform-message\n", "READY\t201\t9001\t17\u0000\n")) {
            refused(() -> line(invalid));
        }
        refused(() -> AndroidInsideChildProtocol.parse(null));
        byte[] excessive = new byte[193]; Arrays.fill(excessive, (byte) 'A'); excessive[192] = '\n';
        refused(() -> AndroidInsideChildProtocol.parse(excessive));
        byte[] nonAscii = "READY\t201\t9001\t17\n".getBytes(StandardCharsets.US_ASCII); nonAscii[0] = (byte) 0xff;
        refused(() -> AndroidInsideChildProtocol.parse(nonAscii));
        refused(() -> new AndroidInsideChildProtocol.Tracker(0));
        AndroidInsideChildProtocol.Tracker clean = live(); clean.stopping();
        require(clean.state() == AndroidInsideChildProtocol.State.STOPPING);
        clean.stopped(complete); require(!clean.cleanup()); require(!clean.mayStartReplacement());
        clean.reaped(); require(clean.cleanup()); require(clean.mayStartReplacement());
        require(clean.state() == AndroidInsideChildProtocol.State.STOPPED);
        AndroidInsideChildProtocol.Tracker exitOnly = live(); exitOnly.stopping(); exitOnly.reaped();
        require(exitOnly.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING);
        require(!exitOnly.cleanup() && !exitOnly.mayStartReplacement());
        // A complete stdout packet can be drained after waitFor, but only its exact true ACK makes cleanup proven.
        exitOnly.stopped(complete); require(exitOnly.cleanup()); require(exitOnly.mayStartReplacement());
        AndroidInsideChildProtocol.Tracker unknown = live(); unknown.stopping();
        unknown.stopped(line("STOPPED\tfalse\t17\n")); unknown.reaped();
        require(unknown.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING);
        require(!unknown.cleanup() && !unknown.mayStartReplacement());
        AndroidInsideChildProtocol.Tracker deadReady = new AndroidInsideChildProtocol.Tracker(17);
        deadReady.spawned(201, 9001); refused(() -> deadReady.ready(ready, false));
        require(deadReady.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING && !deadReady.cleanup());
        for (String changed : Arrays.asList("READY\t202\t9001\t17\n", "READY\t201\t9002\t17\n",
                "READY\t201\t9001\t18\n", "STOPPED\ttrue\t17\n")) {
            AndroidInsideChildProtocol.Tracker pinned = new AndroidInsideChildProtocol.Tracker(17);
            pinned.spawned(201, 9001); refused(() -> pinned.ready(line(changed), true));
            require(pinned.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING && !pinned.cleanup());
        }
        AndroidInsideChildProtocol.Tracker stale = live(); stale.stopping();
        refused(() -> stale.stopped(line("STOPPED\ttrue\t18\n"))); stale.reaped();
        require(!stale.cleanup() && !stale.mayStartReplacement());
        AndroidInsideChildProtocol.Tracker missingIdentity = new AndroidInsideChildProtocol.Tracker(17);
        refused(() -> missingIdentity.ready(ready, true)); require(!missingIdentity.cleanup());
        AndroidInsideChildProtocol.Tracker failed = live(); failed.failed(); failed.stopping();
        require(failed.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING);
        require(!failed.cleanup() && !failed.mayStartReplacement());
        AndroidInsideChildProtocol.Tracker replaced = live();
        refused(() -> replaced.spawned(202, 9002)); require(!replaced.cleanup());
        AndroidInsideChildProtocol.Tracker neverLaunched = new AndroidInsideChildProtocol.Tracker(18);
        neverLaunched.empty(); require(neverLaunched.cleanup() && neverLaunched.mayStartReplacement());
        AndroidInsideChildProtocol.Tracker lateCleanup = live(); lateCleanup.stopping(); lateCleanup.pending();
        require(lateCleanup.state() == AndroidInsideChildProtocol.State.CLEANUP_PENDING);
        lateCleanup.stopped(complete); lateCleanup.reaped(); require(lateCleanup.cleanup());
        AndroidInsideChildProtocol.Tracker malformed = live(); malformed.failed();
        refused(() -> malformed.stopped(complete)); malformed.reaped(); require(!malformed.cleanup());
        AndroidInsideChildProtocol.Tracker duplicate = live(); refused(() -> duplicate.ready(ready, true));
        require(!duplicate.cleanup());
        String boot = "/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar";
        require(Arrays.equals(AndroidInsideChildProtocol.bootClasspath(boot), boot.split(":")));
        for (String invalid : Arrays.asList("", ":/system/framework/framework.jar", boot + ":", boot + "\n",
                "/data/local/tmp/foreign.jar", "/system/framework/../framework.jar", "/system/framework/a b.jar",
                "/apex/com.android.art@123/javalib/core-oj.jar", "/apex/com.foreign/javalib/a.jar",
                "/system/framework/a.so", "/system/framework//framework.jar"))
            refused(() -> AndroidInsideChildProtocol.bootClasspath(invalid));
        refused(() -> AndroidInsideChildProtocol.bootClasspath(null));
        refused(() -> AndroidInsideChildProtocol.bootClasspath(new String(new char[32769]).replace('\0', 'a')));
        String[] many = new String[129]; Arrays.fill(many, "/system/framework/framework.jar");
        refused(() -> AndroidInsideChildProtocol.bootClasspath(String.join(":", many)));
        require(AndroidInsideChildProtocol.trustedBootFile(0, 0100644, true, true));
        // Actual APEX file ownership is system(1000), with mode644 on a read-only mount.
        require(AndroidInsideChildProtocol.trustedBootFile(1000, 0100644, true, true));
        for (int uid : new int[] {-1, 1, 1001, 2000, 10330})
            require(!AndroidInsideChildProtocol.trustedBootFile(uid, 0100644, true, true));
        for (int uid : new int[] {0, 1000}) {
            require(!AndroidInsideChildProtocol.trustedBootFile(uid, 0100664, true, true));
            require(!AndroidInsideChildProtocol.trustedBootFile(uid, 0100646, true, true));
            require(!AndroidInsideChildProtocol.trustedBootFile(uid, 0100644, false, true));
            require(!AndroidInsideChildProtocol.trustedBootFile(uid, 0100644, true, false));
        }
        System.out.println("AndroidInsideChildProtocolTests " + assertions + " assertions");
    }
}
