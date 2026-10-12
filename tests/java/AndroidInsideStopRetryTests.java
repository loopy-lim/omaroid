package dev.loopy.desktop;

import java.util.ArrayList;
import java.util.Arrays;

/** Executes extracted production adapter methods; no Android/Binder/process proof. */
public final class AndroidInsideStopRetryTests {
    static void check(boolean value,String reason) { if(!value)throw new AssertionError(reason); }
    public static void main(String[] args) {
        AndroidInsideStopRetryController c=new AndroidInsideStopRetryController();
        if(args[0].equals("retry")) {
            c.client.failStop=true;
            ArrayList<Boolean> completed=new ArrayList<>();
            c.stop(completed::add);c.worker.runOne();
            check(completed.equals(Arrays.asList(false)),"failed STOP must not claim cleanup");
            check(c.model.generation()==71 && c.model.state()==AndroidInsideStopRetryController.State.CLEANUP_FAILED,
                "failed STOP discarded generation ownership");
            check(!c.rpcBusy,"failed RPC did not retire its busy latch");
            c.stop(completed::add);c.worker.runOne();
            check(c.client.stopGenerations.equals(Arrays.asList(71L,71L)),
                "explicit retry sent STATUS instead of same-generation idempotent STOP");
            check(c.client.statusGenerations.isEmpty(),"explicit retry only observed an unissued STOP");
            check(c.model.generation()==71 && c.model.state()==AndroidInsideStopRetryController.State.STOPPING,
                "pending cooperative cleanup became a false clean result");
        } else if(args[0].equals("busy")) {
            c.stop(clean->{});c.stop(clean->{});
            check(c.rpcBusy && c.worker.jobs.size()==1,"concurrent STOP queued while RPC busy");
            check(c.client.stopGenerations.isEmpty(),"test worker ran outside its explicit boundary");
            c.worker.runOne();
            check(c.client.stopGenerations.equals(Arrays.asList(71L)),"duplicate concurrent STOP reached RPC");
            check(c.model.generation()==71,"pending cleanup released the generation");
        } else if(args[0].equals("poll")) {
            c.stop(clean->{});c.worker.runOne();
            c.main.runTimer();c.worker.runOne();
            check(c.client.stopGenerations.equals(Arrays.asList(71L)),"normal cleanup poll reissued STOP");
            check(c.client.statusGenerations.equals(Arrays.asList(71L)),"normal cleanup poll missed STATUS");
            check(c.model.generation()==71,"status-only pending cleanup released generation");
        } else throw new AssertionError("unknown public test case");
        System.out.println("PASS stop retry "+args[0]);
    }
}
