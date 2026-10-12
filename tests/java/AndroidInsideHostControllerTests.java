package dev.loopy.desktop;

/** Executes the exact production policy without substituting Android or Shizuku. */
public final class AndroidInsideHostControllerTests {
    private static int assertions;
    private static void check(boolean value, String reason) {
        assertions++; if (!value) throw new AssertionError(reason);
    }
    private static AndroidInsideHostController.Model granted() {
        AndroidInsideHostController.Model m = new AndroidInsideHostController.Model();
        check(m.refresh("session-a",true,true,true,2000)>0,"already-granted shell server must bind");
        return m;
    }
    public static void main(String[] ignored) {
        availability(); ready(); stale(); retirement(); death(); closed();manualStop();refused();deadline();
        System.out.println("inside controller assertions=" + assertions);
    }
    private static void availability() {
        AndroidInsideHostController.Model m=new AndroidInsideHostController.Model();
        check(m.refresh("session-a",false,false,false,-1)==0,"not installed must not bind");
        check(m.state()==AndroidInsideHostController.State.NOT_INSTALLED,"not-installed state absent");
        check(m.refresh("session-a",true,false,false,-1)==0,"dead server must not bind");
        check(m.state()==AndroidInsideHostController.State.SERVER_STOPPED,"server status conflated with permission");
        check(m.refresh("session-a",true,true,false,2000)==0,"permission must be explicit");
        check(m.state()==AndroidInsideHostController.State.ACCESS_REQUIRED,"access state absent");
        check(m.refresh("session-a",true,true,true,0)==0,"root UID is unsupported");
        check(m.state()==AndroidInsideHostController.State.UNSUPPORTED_UID,"root rejection hidden");
        check(m.refresh("../bad",true,true,true,2000)==0,"unsafe session accepted");
        check(m.refresh(null,true,true,true,2000)==0,"no Omarchy session must not bind");
        check(m.state()==AndroidInsideHostController.State.IDLE,"no-session state wrong");
    }
    private static void ready() {
        AndroidInsideHostController.Model m=granted(); long ticket=m.attempt();
        check(m.state()==AndroidInsideHostController.State.BINDING,"permission alone is not running");
        check(m.refresh("session-a",true,true,true,2000)==0,"duplicate bind request");
        check(m.bound(ticket,101),"bound callback rejected");
        check(m.state()==AndroidInsideHostController.State.STARTING,"binder alone is not READY");
        check(!m.observe(ticket,101,"READY",0,77,false),"zero child PID accepted");
        check(!m.observe(ticket,101,"READY",42,0,false),"zero child birth accepted");
        check(m.observe(ticket,101,"READY",42,77,false),"exact child ACK rejected");
        check(m.state()==AndroidInsideHostController.State.RUNNING && m.pid()==42 && m.birth()==77,"READY identity not retained");
        check(!m.observe(ticket,101,"READY",43,77,false),"replacement PID accepted");
        check(!m.observe(ticket,101,"READY",42,78,false),"reused PID accepted");
        check(!m.observe(ticket,101,"unknown",42,77,false),"unknown reply accepted");
    }
    private static void stale() {
        AndroidInsideHostController.Model m=granted(); long old=m.attempt();
        long next=m.refresh("session-b",true,true,true,2000);
        check(next>old,"unstarted bind was not retired on token change");
        check(!m.bound(old,100),"late service connection starts retired session");
        check(m.bound(next,102),"current bind rejected");
        check(!m.observe(old,102,"READY",42,77,false),"old attempt callback accepted");
        check(!m.observe(next,100,"READY",42,77,false),"old generation accepted");
        check(m.observe(next,102,"READY",42,77,false),"current ACK failed");
        check(m.session().equals("session-b"),"current token missing");
    }
    private static void retirement() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,103);m.observe(a,103,"READY",42,77,false);
        check(m.refresh("session-b",true,true,true,2000)==0,"new session bound before old cleanup");
        check(m.state()==AndroidInsideHostController.State.STOPPING && m.session().equals("session-a"),"old Hub ownership lost");
        check(!m.observe(a,103,"READY",42,77,false),"late READY cancels stop");
        check(m.observe(a,103,"CLEANUP_PENDING",42,77,false),"pending cleanup not recorded");
        check(!m.observe(a,103,"STOPPED",0,0,false),"unconfirmed cleanup treated as done");
        check(m.generation()==103 && m.state()==AndroidInsideHostController.State.CLEANUP_FAILED,"cleanup obligation discarded");
        check(m.refresh("session-b",true,true,true,2000)==0,"unknown cleanup permitted replacement");
        check(m.requestStop(),"cleanup retry unavailable");
        check(!m.observe(a,102,"STOPPED",0,0,true),"stale cleanup clears current lease");
        check(m.observe(a,103,"STOPPED",0,0,true),"exact reaped cleanup rejected");
        check(m.generation()==0,"clean lease retained");
        check(m.refresh("session-b",true,true,true,2000)>a,"replacement cannot start after cleanup");
    }
    private static void death() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,104);m.observe(a,104,"READY",42,77,false);
        m.died(a-1);check(m.state()==AndroidInsideHostController.State.RUNNING,"old death callback affects current connection");
        m.died(a);check(m.state()==AndroidInsideHostController.State.CLEANUP_FAILED && m.generation()==104,"binder death claims cleanup");
        check(!m.observe(a,104,"READY",42,77,false),"late child callback revives dead transport");
        check(m.refresh("session-a",true,true,true,2000)==0,"death automatically replaces unknown owned backend");
    }
    private static void closed() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,105);m.close();
        check(m.state()==AndroidInsideHostController.State.STOPPING && m.generation()==105,"close abandons live lease");
        check(!m.observe(a,105,"READY",42,77,false),"closed owner becomes running");
        check(m.observe(a,105,"STOPPED",0,0,true),"closed owner cannot confirm retirement");
        check(m.state()==AndroidInsideHostController.State.CLOSED,"close did not finish");
        check(m.refresh("session-b",true,true,true,2000)==0,"closed owner reconnects");
        AndroidInsideHostController.Model pending=granted();long p=pending.attempt();pending.close();
        check(!pending.bound(p,106),"late bind after close starts broker");
    }
    private static void manualStop() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,107);
        m.requestStop();check(m.observe(a,107,"STOPPED",0,0,true),"manual stop failed");
        check(m.refresh("session-a",true,true,true,2000)==0,"health polling undid explicit stop");
        m.retry();check(m.refresh("session-a",true,true,true,2000)>a,"explicit start cannot resume stopped session");
    }
    private static void refused() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,108);
        check(m.observe(a,108,"REFUSED",0,0,true),"exact no-child refusal not accepted");
        check(m.generation()==0 && m.state()==AndroidInsideHostController.State.ERROR,"no-child refusal retains phantom cleanup obligation");
        check(m.refresh("session-a",true,true,true,2000)==0,"refusal immediately retries without user action");
        AndroidInsideHostController.Model live=granted();long l=live.attempt();live.bound(l,109);live.observe(l,109,"READY",42,77,false);
        check(!live.observe(l,109,"REFUSED",0,0,true),"refusal erases an already observed child");
        check(live.generation()==109,"running lease lost on invalid clean refusal");
    }
    private static void deadline() {
        AndroidInsideHostController.Model m=granted();long a=m.attempt();m.bound(a,110);
        check(!m.expire(a-1,110,200,200),"retired attempt deadline affects current owner");
        check(!m.expire(a,109,200,200),"retired generation deadline affects current owner");
        check(!m.expire(a,110,199,200),"deadline fired early");
        check(m.expire(a,110,200,200),"blocked START has no independent deadline");
        check(m.generation()==110 && m.state()==AndroidInsideHostController.State.CLEANUP_FAILED,
            "timeout fabricated cleanup or allowed replacement");
        check(m.refresh("session-b",true,true,true,2000)==0,"timeout admits another child");
        check(m.observe(a,110,"STOPPED",0,0,true),"late exact retirement proof cannot recover timeout");
        check(!m.expire(a,110,300,200),"completed owner changed by stale timeout");
        AndroidInsideHostController.Model binding=granted();long b=binding.attempt();
        check(binding.expire(b,0,200,200),"bind never returning has no deadline");
        check(binding.state()==AndroidInsideHostController.State.ERROR && binding.generation()==0,
            "empty bind timeout invented a child");
        check(!binding.bound(b,111),"late service callback starts expired attempt");
    }
}
