package dev.loopy.desktop;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Pure send-admission behavior. No socket, proc, Android, or kernel-accept proof. */
public final class AndroidInsideSendGuardTests {
    private static int checks;
    public static void main(String[] ignored) throws Exception {
        instantFullFrame(); periodicChecks(); eachAttemptChecksIdentity(); packetEndChecksBirth();
        retriesKeepDeadline(); checksConsumeBudget(); backwardClock(); failedIoPoisonsPacket(); nextPacketIsFresh(); invalidAttempt();
        System.out.println("PASS inside send guard: " + checks + " assertions");
    }
    private static final class Rig {
        long now = 100, birth = 99, fd = 42;
        int uid = 10330, pid = 1234, fast, full, writes;
        long fastCost, fullCost;
        boolean stopped, denyFull;
        final List<String> order = new ArrayList<>();
        final AndroidInsideSendGuard guard = new AndroidInsideSendGuard(() -> now, () -> {
            fast++; order.add("fast"); now += fastCost;
            if (stopped || fd != 42 || uid != 10330 || pid != 1234) throw new IOException("identity");
        }, () -> {
            full++; order.add("full"); now += fullCost;
            if (birth != 99 || denyFull) throw new IOException("birth");
        });
        void write(int size) throws Exception { guard.beforeAttempt(size); writes++; }
        void flush() throws Exception { guard.endPacket(); }
    }
    // Removing packet-scoped batching restores hundreds of expensive checks for one frame.
    private static void instantFullFrame() throws Exception {
        Rig r = new Rig(); int remaining = 15996416;
        while (remaining > 0) { int chunk = Math.min(remaining, 65536); r.write(chunk); remaining -= chunk; }
        r.flush();
        check(r.writes == 245, "full geometry was not sent in bounded attempts");
        check(r.fast == 246, "each attempt and flush must check retained identity");
        check(r.full == 2, "instant packet requires full start and full end, not per-chunk proc reads");
        check(r.order.subList(0, 2).equals(Arrays.asList("fast", "full")), "start admitted before fast/full checks");
        check(r.order.subList(r.order.size() - 2, r.order.size()).equals(Arrays.asList("fast", "full")),
            "flush omitted mandatory full check");
    }
    // Fast activity must not reset the expensive check interval.
    private static void periodicChecks() throws Exception {
        Rig r = new Rig(); r.write(65536); r.now = 107; r.write(1);
        check(r.full == 1, "full check repeated before interval");
        r.now = 108; r.write(1); check(r.full == 2, "8ms boundary skipped full check");
        r.now = 115; r.write(1); check(r.full == 2, "period moved backwards");
        r.now = 116; r.birth = 100;
        denied(() -> r.write(1)); check(r.writes == 4 && r.full == 3, "periodic birth replacement admitted");
        poisoned(r);
    }
    // A swapped descriptor, changed SO_PEERCRED, or stop is never interval-cached.
    private static void eachAttemptChecksIdentity() throws Exception {
        for (int change = 0; change < 4; change++) {
            Rig r = new Rig(); r.write(1);
            if (change == 0) r.fd = 43;
            else if (change == 1) r.uid = 2000;
            else if (change == 2) r.pid = 1235;
            else r.stopped = true;
            denied(() -> r.write(1));
            check(r.writes == 1 && r.fast == 2 && r.full == 1, "fast identity failure reached write/full check");
            poisoned(r);
        }
    }
    // A packet ending before the next periodic check still needs an authoritative birth witness.
    private static void packetEndChecksBirth() throws Exception {
        Rig r = new Rig(); r.write(1); r.now = 101; r.birth = 100;
        denied(r::flush); check(r.full == 2, "flush reused cached birth"); poisoned(r);
        Rig refused = new Rig(); refused.denyFull = true;
        denied(() -> refused.write(1)); check(refused.writes == 0, "start refusal wrote bytes"); poisoned(refused);
    }
    // EAGAIN/partial writes call beforeAttempt again, without restarting the packet's budget.
    private static void retriesKeepDeadline() throws Exception {
        Rig r = new Rig(); r.guard.beforeAttempt(65536);
        r.now = 120; r.guard.beforeAttempt(65536);
        r.now = 140; r.guard.beforeAttempt(65536);
        check(r.fast == 3 && r.full == 3, "EAGAIN retries skipped periodic identity");
        r.now = 3099; r.guard.beforeAttempt(1);
        r.now = 3100; denied(() -> r.guard.beforeAttempt(1)); poisoned(r);
        Rig flush = new Rig(); flush.write(1); flush.now = 3100;
        denied(flush::flush); poisoned(flush);
    }
    // Expensive checks cannot admit an already-expired write or postpone the periodic sample.
    private static void checksConsumeBudget() throws Exception {
        Rig delayed = new Rig(); delayed.fullCost = 3000;
        denied(() -> delayed.write(1)); check(delayed.writes == 0, "slow full check bypassed deadline"); poisoned(delayed);
        Rig periodic = new Rig(); periodic.write(1); periodic.fastCost = 8; periodic.write(1);
        check(periodic.full == 2, "time inside fast check skipped periodic full check");
        Rig flush = new Rig(); flush.write(1); flush.fullCost = 3000;
        denied(flush::flush); poisoned(flush);
    }
    // Both an in-packet rollback and a rollback between packets invalidate the connection guard.
    private static void backwardClock() throws Exception {
        Rig r = new Rig(); r.write(1); r.now = 99;
        denied(() -> r.write(1)); poisoned(r);
        Rig next = new Rig(); next.write(1); next.now = 101; next.flush(); next.now = 100;
        denied(() -> next.write(1)); poisoned(next);
        Rig negative = new Rig(); negative.now = -1;
        denied(() -> negative.write(1)); check(negative.writes == 0, "negative clock admitted");
        Rig huge = new Rig(); huge.now = Long.MAX_VALUE - 2; huge.write(1); huge.now = Long.MAX_VALUE; huge.flush();
        check(huge.full == 2, "deadline arithmetic overflow rejected finite packet");
    }
    // A transport IOException after a partial write cannot be followed by a fresh packet header.
    private static void failedIoPoisonsPacket() throws Exception {
        Rig r = new Rig(); r.write(65536); r.guard.failed(); poisoned(r);
        Rig empty = new Rig(); empty.guard.failed(); denied(() -> empty.write(1));
        check(empty.fast == 0 && empty.full == 0, "failed transport restarted checks");
    }
    // Only a successful flush retires the per-packet timing state; no cache spans packets.
    private static void nextPacketIsFresh() throws Exception {
        Rig r = new Rig(); r.write(1); r.flush(); r.write(1); r.flush();
        check(r.full == 4, "full check leaked across packet boundary");
        Rig identity = new Rig(); identity.write(1); identity.flush(); identity.birth = 100;
        denied(() -> identity.write(1)); check(identity.writes == 1, "new packet inherited old birth admission");
        Rig slow = new Rig(); slow.write(1); slow.now = 3099; slow.flush();
        slow.now = 3100; slow.write(1); slow.flush(); check(slow.writes == 2, "successful flush failed to retire budget");
    }
    private static void invalidAttempt() throws Exception {
        for (int size : new int[] {-1, 0, 65537, Integer.MAX_VALUE}) {
            Rig r = new Rig(); denied(() -> r.write(size));
            check(r.writes == 0, "invalid chunk admitted"); poisoned(r);
        }
        Rig noPacket = new Rig(); denied(noPacket::flush); poisoned(noPacket);
    }
    private static void poisoned(Rig r) throws Exception {
        int fast = r.fast, full = r.full, writes = r.writes;
        denied(() -> r.write(1)); denied(r::flush);
        check(r.fast == fast && r.full == full && r.writes == writes, "failed packet resumed validation/write");
    }
    private interface Throwing { void run() throws Exception; }
    private static void denied(Throwing task) throws Exception {
        try { task.run(); throw new AssertionError("unsafe send admitted"); }
        catch (IOException expected) { checks++; }
    }
    private static void check(boolean value, String reason) { checks++; if (!value) throw new AssertionError(reason); }
}
