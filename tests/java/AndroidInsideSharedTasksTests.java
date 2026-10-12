package dev.loopy.desktop;

import java.lang.reflect.*;import java.util.*;import java.util.concurrent.*;
import dev.loopy.desktop.AndroidInsideProtocol.Stamp;
import dev.loopy.desktop.AndroidInsideProtocol.Target;
import dev.loopy.desktop.AndroidInsideTargetGuard.*;

/** Real Tickets and admission. Reflection selects the legacy baseline only while the new source is absent. */
public final class AndroidInsideSharedTasksTests {
    static final String SESSION="public-session",BASE="public.browser/public.browser.Main";
    static final String REAL="public.browser/public.browser.ChromeTabbed",APK="/data/app/public-owned/base.apk";
    static final int UID=10123;static int assertions;static boolean groupBranch;
    interface Attempt {void run()throws Exception;}
    static void check(boolean value,String fixed){if(!value)throw new AssertionError(fixed);assertions++;}
    static void refused(Reason expected,Attempt action)throws Exception{
        try{action.run();}catch(Refused failure){check(failure.reason==expected,"wrong task refusal reason");return;}
        throw new AssertionError("unsafe task admission was allowed");
    }
    static void blocked(Attempt action)throws Exception{
        try{action.run();}catch(IllegalStateException|IllegalArgumentException failure){assertions++;return;}
        throw new AssertionError("unsafe group reservation was allowed");
    }
    static Object call(Object object,String name,Class<?>[] types,Object... arguments)throws Exception{
        Method method=object.getClass().getDeclaredMethod(name,types);method.setAccessible(true);
        return invoke(method,object,arguments);
    }
    static Object invoke(Method method,Object object,Object... arguments)throws Exception{
        try{return method.invoke(object,arguments);}catch(InvocationTargetException wrapped){
            Throwable cause=wrapped.getCause();if(cause instanceof Exception)throw (Exception)cause;
            if(cause instanceof Error)throw (Error)cause;throw new AssertionError("unexpected invocation throwable");}
    }
    static Descriptor descriptor(int uid,int mode,int doc,String source){
        Activity launcher=new Activity(BASE,"public.browser",source,uid,mode,doc,
            "public.browser.ChromeTabbed",0,true,true,true,null);
        Activity actual=new Activity(REAL,"public.browser",source,uid,mode,doc,null,0,false,true,true,null);
        return new Descriptor(launcher,actual);
    }
    static TaskRecord row(int task,int display,int uid){return new TaskRecord(task,display,uid,BASE,REAL,REAL,BASE);}
    static TaskRecord other(int task){return new TaskRecord(task,0,11000,"public.other/public.other.Main",null);}
    static Snapshot snapshot(TaskRecord... rows){return new Snapshot(true,257,Arrays.asList(rows));}
    static Stamp stamp(int value){return new Stamp(SESSION,String.format(Locale.ROOT,"%032x",value),1);}
    static Target target(int uid){return new Target(BASE,uid);}
    static final class Actual {
        final Class<?> shared,group,owned;
        Actual()throws Exception{
            Class<?> s=null,g=null,o=null;
            try{s=Class.forName("dev.loopy.desktop.AndroidInsideTargetGuard$SharedTasks");}catch(ClassNotFoundException baseline){}
            try{g=Class.forName("dev.loopy.desktop.AndroidInsideTaskGroup");o=Class.forName("dev.loopy.desktop.AndroidInsideTaskGroup$Owned");}
            catch(ClassNotFoundException baseline){g=null;o=null;}
            check((s==null)==(g==null),"partial shared-task production source");shared=s;group=g;owned=o;
        }
        Object registry()throws Exception{
            if(group==null)return null;Constructor<?> ctor=group.getDeclaredConstructor(String.class,long.class);ctor.setAccessible(true);
            return ctor.newInstance(SESSION,1L);
        }
        Object begin(Object registry,int nonce,int uid)throws Exception{
            return registry==null?null:call(registry,"begin",new Class<?>[]{Stamp.class,Target.class},stamp(nonce),target(uid));
        }
        Object proof(Ticket ticket,Attempt hook)throws Exception{
            return Proxy.newProxyInstance(owned.getClassLoader(),new Class<?>[]{owned},(proxy,method,args)->{
                check(method.getName().equals("permits")&&args.length==2,"unexpected owned callback");
                if(hook!=null)hook.run();return share(ticket,(Descriptor)args[0],(TaskRecord)args[1]);});
        }
        boolean share(Ticket ticket,Descriptor descriptor,TaskRecord row)throws Exception{
            return (Boolean)call(ticket,"mayShare",new Class<?>[]{Descriptor.class,TaskRecord.class},descriptor,row);
        }
        void publish(Object reservation,Ticket ticket,Attempt hook)throws Exception{
            if(reservation!=null)call(reservation,"publish",new Class<?>[]{owned},proof(ticket,hook));
        }
        Ticket admit(Descriptor descriptor,Snapshot snapshot,Object reservation)throws Exception{
            if(shared==null)return AndroidInsideTargetGuard.admit(descriptor,snapshot);
            return (Ticket)invoke(AndroidInsideTargetGuard.class.getMethod("admit",Descriptor.class,Snapshot.class,shared),
                null,descriptor,snapshot,reservation);
        }
        void checkReservation(Object r)throws Exception{call(r,"check",new Class<?>[]{});}
        void retire(Object r)throws Exception{call(r,"retire",new Class<?>[]{});}
        void finish(Object r,boolean clean)throws Exception{call(r,"finish",new Class<?>[]{boolean.class},clean);}
        boolean permits(Object r,Descriptor d,TaskRecord row)throws Exception{
            return (Boolean)call(r,"permits",new Class<?>[]{Descriptor.class,TaskRecord.class},d,row);
        }
    }
    static final class First {
        final Actual actual=new Actual();final Object group=actual.registry();
        final Descriptor descriptor=descriptor(UID,4,0,APK);final TaskRecord row=row(500,20,UID);
        final Ticket ticket;final Object reservation;
        First()throws Exception{
            reservation=actual.begin(group,1,UID);ticket=AndroidInsideTargetGuard.admit(descriptor,snapshot());
            ticket.started(0);check(ticket.claim(20,Collections.singletonList(row))==500,"first actual ticket not claimed");
            actual.publish(reservation,ticket,null);
        }
    }
    static Ticket concurrentAdmission(First first,Object second,Snapshot snapshot)throws Exception{
        try{return first.actual.admit(first.descriptor,snapshot,second);}
        catch(Refused denial){throw new AssertionError("claimed current-generation mode4 task must allow a distinct concurrent lease; actual refusal="+denial.reason,denial);}
    }
    static void concurrent()throws Exception{
        First first=new First();Object second=first.actual.begin(first.group,2,UID);
        Ticket next=concurrentAdmission(first,second,snapshot(first.row,other(40)));
        next=next.recheck(first.descriptor,snapshot(first.row,other(41)));next.started(0);
        TaskRecord b=row(501,21,UID);check(next.claim(21,Collections.singletonList(b))==501,"second fresh task not claimed");
        check(first.ticket.mayRemove(first.row)&&next.mayRemove(b),"independent claimed ownership lost");
        check(!next.mayRemove(first.row)&&!first.ticket.mayRemove(b),"concurrent lease acquired another task");
        final Ticket checked=next;
        for(int id:new int[]{40,41,500}){
            Ticket reuse=concurrentAdmission(first,second,snapshot(first.row,other(40))).recheck(first.descriptor,snapshot(first.row,other(41)));
            reuse.started(0);final Ticket candidate=reuse;
            refused(Reason.PRIOR_TASK,()->candidate.claim(21,Collections.singletonList(row(id,21,UID))));
            check(!candidate.mayRemove(row(id,21,UID)),"prior task acquired for cleanup");
        }
        check(!checked.mayReleaseDisplay(20,Collections.singletonList(first.row)),"second lease released first VD");
        check(first.actual.share(first.ticket,first.descriptor,first.row),"claimed live mode4 ticket not shareable");
        for(TaskRecord bad:Arrays.asList(row(501,20,UID),row(500,0,UID),row(500,20,UID+1),
                new TaskRecord(500,20,UID,BASE,"public.other/public.other.Main",REAL,BASE),
                new TaskRecord(500,20,UID,BASE,REAL,REAL,null))){
            check(!first.actual.share(first.ticket,first.descriptor,bad),"invalid ownership became share proof");}
        check(!first.actual.share(first.ticket,descriptor(UID,4,0,APK+".changed"),first.row),"changed PM source shared old task");
        check(!first.actual.share(AndroidInsideTargetGuard.admit(first.descriptor,snapshot()),first.descriptor,first.row),"unclaimed ticket shared task");
        groupCases(first.actual);groupBranch=true;
    }
    static void unowned()throws Exception{
        First first=new First();Object second=first.actual.begin(first.group,2,UID);
        for(TaskRecord bad:Arrays.asList(row(600,0,UID),row(600,22,UID),
                new TaskRecord(600,22,UID,"public.other/public.other.Main",null),
                new TaskRecord(600,22,11000,"public.other/public.other.Main",BASE),
                new TaskRecord(600,22,11000,"public.other/public.other.Main",null,REAL,null),
                new TaskRecord(600,22,11000,"public.other/public.other.Main",null,null,BASE))){
            refused(Reason.TASK_CONFLICT,()->first.actual.admit(first.descriptor,snapshot(bad),second));}
    }
    static void legacy()throws Exception{
        First first=new First();refused(Reason.TASK_CONFLICT,()->AndroidInsideTargetGuard.admit(first.descriptor,snapshot(first.row)));
        for(int mode:new int[]{0,2}){Descriptor d=new Descriptor(BASE,UID,mode,0,null,0);
            refused(Reason.TASK_CONFLICT,()->AndroidInsideTargetGuard.admit(d,snapshot(row(600,22,UID))));}
    }
    static void changed()throws Exception{
        Descriptor d=descriptor(UID,4,0,APK);Ticket ticket=AndroidInsideTargetGuard.admit(d,snapshot());
        for(Descriptor bad:Arrays.asList(descriptor(UID+1,4,0,APK),descriptor(UID,4,0,APK+".changed"))){
            refused(Reason.TARGET_CHANGED,()->ticket.recheck(bad,snapshot()));}
    }
    /** Never counted as executed in baseline RED. Eventual GREEN must print the explicit true marker. */
    static void groupCases(Actual actual)throws Exception{
        Object group=actual.registry(),opening=actual.begin(group,10,UID);
        blocked(()->actual.begin(group,11,UID));actual.checkReservation(opening);
        actual.retire(opening);blocked(()->actual.begin(group,12,UID));
        actual.finish(opening,false);blocked(()->actual.begin(group,13,UID));
        Object fresh=actual.registry(),a=actual.begin(fresh,20,UID);Ticket owner=AndroidInsideTargetGuard.admit(descriptor(UID,4,0,APK),snapshot());
        owner.started(0);TaskRecord own=row(700,30,UID);owner.claim(30,Collections.singletonList(own));actual.publish(a,owner,null);
        Object b=actual.begin(fresh,21,UID);check(actual.permits(b,descriptor(UID,4,0,APK),own),"active exact owner not shared");
        actual.retire(a);blocked(()->actual.checkReservation(b));blocked(()->actual.begin(fresh,22,UID));
        actual.finish(a,true);actual.retire(b);actual.finish(b,true);
        Object c=actual.begin(fresh,23,UID);actual.checkReservation(c);actual.retire(c);actual.finish(c,true);
        // Ownership callback must run outside the group mutex and be bracketed by the same scope epoch.
        Object callbacks=actual.registry(),r=actual.begin(callbacks,30,UID);final Object[] unrelated=new Object[1];
        actual.publish(r,owner,()->{Thread worker=new Thread(()->{try{unrelated[0]=actual.begin(callbacks,31,UID+1);}catch(Exception failure){throw new AssertionError(failure);}});
            worker.setDaemon(true);worker.start();worker.join(500);check(!worker.isAlive(),"owned callback executed under group lock");});
        Object reader=actual.begin(callbacks,32,UID);check(actual.permits(reader,descriptor(UID,4,0,APK),own),"callback proof rejected exact task");
        check(unrelated[0]!=null,"outside-lock callback did not reserve unrelated UID");
        Object racing=actual.registry(),old=actual.begin(racing,40,UID);actual.publish(old,owner,()->actual.retire(old));
        Object next=actual.begin(racing,41,UID);
        try{check(!actual.permits(next,descriptor(UID,4,0,APK),own),"retired callback returned stale ownership");}
        catch(IllegalStateException denied){assertions++;}
        blocked(()->actual.begin(racing,42,UID));
        Object budget=actual.registry();
        for(int i=0;i<8;i++){int uid=UID+i;Object entry=actual.begin(budget,100+i,uid);Descriptor d=descriptor(uid,4,0,APK);
            Ticket ticket=AndroidInsideTargetGuard.admit(d,snapshot());ticket.started(0);TaskRecord row=row(800+i,40+i,uid);
            ticket.claim(40+i,Collections.singletonList(row));actual.publish(entry,ticket,null);}
        blocked(()->actual.begin(budget,109,UID+9));
        Object wrongScope=actual.registry();
        blocked(()->call(wrongScope,"begin",new Class<?>[]{Stamp.class,Target.class},new Stamp(SESSION,String.format(Locale.ROOT,"%032x",110),2),target(UID)));
    }
    public static void main(String[] args)throws Exception{
        System.out.println("group_branch_executed=false baseline_marker");
        switch(args[0]){case "concurrent":concurrent();break;case "unowned":unowned();break;
            case "legacy":legacy();break;case "changed":changed();break;default:throw new AssertionError("unknown public case");}
        System.out.println("PASS shared-tasks case="+args[0]+" assertions="+assertions+" group_branch_executed="+groupBranch);
    }
}
