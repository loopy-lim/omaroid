package dev.loopy.desktop;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;

/** Host-only actual guard/classifier/scanner; no observed tablet cause is asserted. */
public final class AndroidInsideSendDiagnosticTests {
    private static int assertions;
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new AssertionError("fixed diagnostic case required");
        switch (args[0]) {
            case "timeout": timeout(); break;
            case "flush": flush(); break;
            case "wrappers": wrappers(); break;
            case "privacy": privacy(); break;
            case "identity": identity(); break;
            case "other": other(); break;
            default: throw new AssertionError("unknown diagnostic case");
        }
        System.out.println("PASS send diagnostic: " + assertions + " assertions");
    }
    private static final class Rig {
        long now = 100, fastCost, fullCost;
        int fast, full, writes;
        Exception rejected;
        final AndroidInsideSendGuard guard = new AndroidInsideSendGuard(() -> now, () -> {
            fast++; now += fastCost; if (rejected != null) throw rejected;
        }, () -> { full++; now += fullCost; });
        void write() throws IOException { guard.beforeAttempt(65536); writes++; }
    }
    private interface Work { void run() throws Exception; }
    private static IOException refused(Work work) throws Exception {
        try { work.run(); throw new AssertionError("unsafe send diagnostic operation admitted"); }
        catch (IOException expected) { return expected; }
    }
    private static void typed(Throwable failure) {
        check(failure.getClass().getName().equals("dev.loopy.desktop.AndroidInsideSendGuard$TimeoutFailure"),
            "packet timeout did not retain a typed cause");
        check(SendDiagnosticShell.failureCode(failure).equals("inside-send-timeout"),
            "typed timeout became generic platform I/O");
    }
    private static IOException actualTimeout() throws Exception {
        Rig r = new Rig(); r.write(); r.now = 3100;
        IOException failure = refused(r::write);
        check(r.writes == 1, "expired partial packet wrote another chunk");
        return failure;
    }
    private static void timeout() throws Exception {
        IOException failure = actualTimeout(); typed(failure);
        String line = SendDiagnosticShell.failureLine(SendDiagnosticShell.Stage.FRAME_WRITE, failure, 2);
        check(line.equals("LOOPY_INSIDE_FAILURE stage=FRAME_WRITE reason=inside-send-timeout sequence=2"),
            "fixed timeout line lost stage or sequence");
        AndroidInsideChildDiagnostic.Scanner scanner = new AndroidInsideChildDiagnostic.Scanner();
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.US_ASCII);
        scanner.accept(bytes, 0, 7); scanner.accept(bytes, 7, bytes.length - 7);
        AndroidInsideChildDiagnostic.Record row = scanner.first();
        check(row != null && row.stage.equals("FRAME_WRITE") && row.reason.equals("inside-send-timeout")
            && row.sequence == 2, "real scanner discarded typed timeout");
    }
    private static void flush() throws Exception {
        Rig r = new Rig(); r.write(); r.now = 3100;
        typed(refused(r.guard::endPacket));
        check(r.full == 1, "expired flush invoked another full check");
        Rig costly = new Rig(); costly.fullCost = 3000;
        typed(refused(costly::write)); check(costly.writes == 0, "slow initial check wrote after deadline");
        Rig finalCheck = new Rig(); finalCheck.write(); finalCheck.fullCost = 3000;
        typed(refused(finalCheck.guard::endPacket));
        check(SendDiagnosticShell.failureCode(refused(finalCheck::write)).equals("platform-io"),
            "poisoned guard fabricated a second timeout");
    }
    private static void wrappers() throws Exception {
        IOException failure = actualTimeout(); typed(failure);
        Throwable wrapped = new InvocationTargetException(new IOException("opaque outer wrapper", failure));
        check(SendDiagnosticShell.failureCode(wrapped).equals("inside-send-timeout"),
            "actual unwrap lost nested typed timeout");
        String line = SendDiagnosticShell.failureLine(SendDiagnosticShell.Stage.FRAME_WRITE, wrapped, 2);
        check(line.equals("LOOPY_INSIDE_FAILURE stage=FRAME_WRITE reason=inside-send-timeout sequence=2"),
            "wrapper message escaped fixed diagnostic");
    }
    private static final class MessageTrap extends IOException {
        MessageTrap() { super("inside-send-timeout"); }
        @Override public String getMessage() { throw new AssertionError("ordinary message inspected"); }
        @Override public String toString() { throw new AssertionError("ordinary exception rendered"); }
    }
    private static void privacy() {
        for (IOException failure : new IOException[] {new IOException("inside-send-timeout"), new MessageTrap()}) {
            check(SendDiagnosticShell.failureCode(failure).equals("platform-io"),
                "ordinary I/O message was promoted to trusted timeout");
            check(SendDiagnosticShell.failureLine(SendDiagnosticShell.Stage.FRAME_WRITE, failure, 2)
                .equals("LOOPY_INSIDE_FAILURE stage=FRAME_WRITE reason=platform-io sequence=2"),
                "ordinary message entered fixed diagnostic output");
        }
    }
    private static void identity() throws Exception {
        Rig r = new Rig(); r.write(); r.rejected = new AndroidInsideDisplay.FixedFailure("inside-peer-replaced");
        IOException failed = refused(r::write);
        check(r.writes == 1 && SendDiagnosticShell.failureCode(failed).equals("inside-peer-replaced"),
            "identity refusal became a timeout or lost existing fixed cause");
        check(SendDiagnosticShell.failureCode(new IOException("opaque wrapper",
            new android.system.ErrnoException("opaque syscall", 32))).equals("platform-errno"),
            "errno unwrap was relabeled timeout");
        check(SendDiagnosticShell.failureCode(new AndroidInsideTargetGuard.Refused()).equals("target-TARGET_CHANGED"),
            "target guard classification changed");
        check(SendDiagnosticShell.failureCode(new AndroidInsideBrokerPolicy.Rejected()).equals("policy-TASK_MISMATCH"),
            "policy classification changed");
    }
    private static void other() throws Exception {
        Rig clock = new Rig(); clock.write(); clock.now = 99;
        Rig chunk = new Rig(), empty = new Rig(), failed = new Rig(); failed.guard.failed();
        IOException[] failures = {refused(clock::write), refused(() -> chunk.guard.beforeAttempt(0)),
            refused(empty.guard::endPacket), refused(failed::write)};
        for (IOException failure : failures) {
            check(!failure.getClass().getName().endsWith("$TimeoutFailure")
                && SendDiagnosticShell.failureCode(failure).equals("platform-io"),
                "non-timeout guard was promoted to timeout");
        }
        check(chunk.writes == 0 && failed.writes == 0 && clock.writes == 1,
            "non-timeout refusal changed write admission");
    }
    private static void check(boolean value, String label) {
        assertions++; if (!value) throw new AssertionError(label);
    }
}
