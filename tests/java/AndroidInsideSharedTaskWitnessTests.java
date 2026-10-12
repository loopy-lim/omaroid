package dev.loopy.desktop;

import java.util.*;
import dev.loopy.desktop.AndroidInsideProtocol.Stamp;
import dev.loopy.desktop.AndroidInsideProtocol.Target;
import dev.loopy.desktop.AndroidInsideTargetGuard.*;

/** The extracted production callback owns an actual claimed Ticket; no private content or Android calls. */
public final class AndroidInsideSharedTaskWitnessTests {
    static final String SESSION="public-session",BASE="public.browser/public.browser.Main";
    static final String REAL="public.browser/public.browser.ChromeTabbed",APK="/data/app/public-owned/base.apk";
    static final int UID=10123;static int starts,assertions;
    static void check(boolean value,String fixed){if(!value)throw new AssertionError(fixed);assertions++;}
    static Stamp stamp(int nonce){return new Stamp(SESSION,String.format(Locale.ROOT,"%032x",nonce),1);}
    static Descriptor descriptor(){return new Descriptor(
        new Activity(BASE,"public.browser",APK,UID,4,0,"public.browser.ChromeTabbed",0,true,true,true,null),
        new Activity(REAL,"public.browser",APK,UID,4,0,null,0,false,true,true,null));}
    static TaskRecord row(int task,int display,int uid,String base,String top,String real,String original){
        return new TaskRecord(task,display,uid,base,top,real,original);}
    static TaskRecord row(int task,int display){return row(task,display,UID,BASE,REAL,REAL,BASE);}
    static Snapshot snapshot(TaskRecord... rows){return new Snapshot(true,257,Arrays.asList(rows));}
    static final class Fixture {
        final Descriptor target=descriptor();final TaskRecord global=row(500,20);
        final AndroidInsideTaskGroup group=new AndroidInsideTaskGroup(SESSION,1);
        final AndroidInsideTaskGroup.Reservation first=group.begin(stamp(1),new Target(BASE,UID));
        final Ticket owner=AndroidInsideTargetGuard.admit(target,snapshot(),first);
        final AndroidInsideDisplay display;
        final AndroidInsideTaskGroup.Reservation second;
        Fixture(TaskRecord current){
            owner.started(0);check(owner.claim(20,Collections.singletonList(global))==500,"first actual ticket not claimed");
            display=new AndroidInsideDisplay(owner,current);first.publish(display::sharedTask);
            second=group.begin(stamp(2),new Target(BASE,UID));
        }
        Ticket beforeStart(){
            Ticket next=AndroidInsideTargetGuard.admit(target,snapshot(global),second);
            next=next.recheck(target,snapshot(global));starts++;return next;
        }
    }
    static void stale(){
        List<TaskRecord> invalid=Arrays.asList(null,row(500,0),row(501,20),
            row(500,20,UID+1,BASE,REAL,REAL,BASE),
            row(500,20,UID,REAL,REAL,REAL,BASE),
            row(500,20,UID,BASE,REAL,null,BASE),
            row(500,20,UID,BASE,REAL,BASE,BASE),
            row(500,20,UID,BASE,REAL,REAL,null),
            row(500,20,UID,BASE,REAL,REAL,REAL),
            row(500,20,UID,BASE,"public.other/public.other.Main",REAL,BASE));
        int blocked=0;
        for(TaskRecord current:invalid){Fixture fixture=new Fixture(current);
            try{fixture.beforeStart();}catch(IllegalStateException refusal){blocked++;}
            check(fixture.owner.mayRemove(fixture.global),"stale proof changed existing cleanup lease");}
        check(starts==0&&blocked==invalid.size(),"stale global row bypassed current owned-task witness and permitted new start");
    }
    static void healthy(){
        for(String top:new String[]{REAL,"public.browser/public.browser.NewTabActivity"}){
            Fixture fixture=new Fixture(row(500,20,UID,BASE,top,REAL,BASE));Ticket next=fixture.beforeStart();
            next.started(0);TaskRecord distinct=row(501,21);
            check(next.claim(21,Collections.singletonList(distinct))==501,"healthy second lease not claimed");
            check(next.mayRemove(distinct)&&!next.mayRemove(fixture.global),"healthy new lease acquired old cleanup task");
            check(fixture.owner.mayRemove(fixture.global)&&!fixture.owner.mayRemove(distinct),"healthy old lease acquired new cleanup task");
            Ticket reused=fixture.beforeStart();reused.started(0);
            try{reused.claim(21,Collections.singletonList(row(500,21)));throw new AssertionError("shared prior ID acquired new ownership");}
            catch(Refused denial){check(denial.reason==Reason.PRIOR_TASK,"prior ID protection changed");}
        }
    }
    public static void main(String[] args){
        if(args[0].equals("stale"))stale();else if(args[0].equals("healthy"))healthy();else throw new AssertionError("unknown public case");
        System.out.println("PASS actual sharedTask live witness case="+args[0]+" assertions="+assertions+" starts="+starts);
    }
}
