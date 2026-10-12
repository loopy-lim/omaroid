package dev.loopy.desktop;

import android.os.SystemClock;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Fixed parent control pipe for the owned Shizuku child; ordinary ADB argv stays compatible. */
final class AndroidInsideSupervisor {
    private AndroidInsideSupervisor() { }
    static void run(String[] args) {
        boolean supervised = args.length == 7 && "--supervised".equals(args[6]);
        AndroidInsideShell shell = null;
        try {
            shell = new AndroidInsideShell(supervised ? Arrays.copyOf(args, 6) : args);
            if (supervised) {
                final AndroidInsideShell owned = shell;
                AtomicBoolean announced = new AtomicBoolean();
                shell.supervisedReady(() -> {
                    if (!announced.compareAndSet(false, true)) return;
                    AndroidInsideProtocol.BackendIdentity value = owned.backend();
                    System.out.println("READY\t" + value.pid + "\t" + value.birth + "\t" + value.generation);
                    System.out.flush();
                });
                Thread control = new Thread(() -> {
                    try {
                        byte[] line = new byte[6]; int count = 0;
                        while (count < line.length) {
                            int value = System.in.read(); if (value < 0) break;
                            line[count++] = (byte) value; if (value == '\n') break;
                        }
                        // EOF and malformed parent commands retire the same exact owned child.
                    } catch (IOException unavailable) { }
                    finally { owned.requestStop(); }
                }, "inside-parent-control");
                control.setDaemon(true); control.start();
            }
            shell.serve();
        } catch (Exception failure) {
            System.err.println(AndroidInsideShell.failureLine(AndroidInsideShell.Stage.BOOTSTRAP, failure, 0));
            System.err.println("LOOPY_INSIDE_HOST_UNAVAILABLE");
        } finally {
            if (supervised) {
                final AndroidInsideShell owned = shell;
                if (owned != null) owned.requestStop();
                boolean clean = owned != null && AndroidInsideRetirement.await(owned::drained,
                    owned::cleanupComplete, SystemClock::elapsedRealtime, SystemClock::sleep, 8000);
                long generation = owned == null ? 0 : owned.backend().generation;
                // Startup without a constructed owner has no positive generation and cannot ACK cleanup.
                if (generation > 0) { System.out.println("STOPPED\t" + clean + "\t" + generation); System.out.flush(); }
                if (!clean) for (;;) SystemClock.sleep(500); // Retain unresolved ownership; replacement is refused.
            }
        }
    }
}
