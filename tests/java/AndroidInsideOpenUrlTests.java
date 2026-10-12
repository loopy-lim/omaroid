package dev.loopy.desktop;

import java.io.*;import java.lang.reflect.*;import java.nio.charset.StandardCharsets;import java.nio.file.*;import java.util.*;
import android.content.Intent;import dev.loopy.desktop.AndroidInsideProtocol.*;

/** Only public fixture URIs; failures print case IDs/fixed reasons, never URI values. */
public final class AndroidInsideOpenUrlTests {
    static final String COMPONENT="org.chromium.chrome/com.google.android.apps.chrome.Main";
    static final String PUBLIC="https://example.test/fixture?one=1#frag";
    static final Target TARGET=new Target(COMPONENT,10372);
    static final Stamp STAMP=new Stamp("session-1","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1);
    static final Geometry GEOMETRY=new Geometry(1,320,240,160);
    static void text(DataOutputStream out,String value)throws Exception{byte[] b=value.getBytes(StandardCharsets.US_ASCII);out.writeShort(b.length);out.write(b);}
    static byte[] packet(int action,int compact,String uri,String component,int task,int display)throws Exception{
        ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream out=new DataOutputStream(b);
        out.writeInt(0x4c495031);out.writeByte(1);out.writeByte(action);text(out,STAMP.session);text(out,STAMP.window);out.writeLong(1);out.writeLong(1);
        text(out,component);out.writeInt(10372);out.writeInt(task);out.writeInt(display);out.writeLong(1);out.writeInt(320);out.writeInt(240);out.writeInt(160);
        out.writeInt(0);out.writeInt(0);out.writeInt(0);out.writeByte(0);
        if(action==12){out.writeByte(compact);text(out,uri);}out.flush();return b.toByteArray();
    }
    static Object field(Object value,String name)throws Exception{return value.getClass().getField(name).get(value);}
    static Command url(int compact)throws Exception{return AndroidInsideProtocol.decode(packet(12,compact,PUBLIC,COMPONENT,0,0));}
    static void decodeDenied(byte[] bytes)throws Exception{try{AndroidInsideProtocol.decode(bytes);throw new AssertionError("invalid public packet admitted");}catch(IOException expected){}}
    static String validate(String value)throws Exception{
        try{return (String)Class.forName("dev.loopy.desktop.AndroidInsideUri").getMethod("validate",String.class).invoke(null,value);}
        catch(InvocationTargetException failure){Throwable cause=failure.getCause();if(cause instanceof IllegalArgumentException)throw (IllegalArgumentException)cause;throw failure;}
    }
    static TaskObservation launch(AndroidInsideDisplay display,String uri)throws Exception{
        try{return (TaskObservation)display.getClass().getDeclaredMethod("launch",String.class).invoke(display,uri);}
        catch(InvocationTargetException failure){Throwable cause=failure.getCause();if(cause instanceof Exception)throw (Exception)cause;throw failure;}
    }
    static void legacy(AndroidInsideDisplay display)throws Exception{display.launch();check(Intent.ACTION_MAIN.equals(display.sent.getAction()),"legacy action changed");check(display.sent.getData()==null,"legacy URI appeared");check(display.sent.getCategories().contains(Intent.CATEGORY_LAUNCHER),"legacy launcher category changed");}
    public static void main(String[] args)throws Exception{
        switch(args[0]){
        case "wire":
            Command opened=url(1);check(opened.action.wire==12&&opened.action.opens(),"action12 not an open");
            check(PUBLIC.equals(field(opened,"initialUrl"))&&Boolean.TRUE.equals(field(opened,"compact")),"initial URI/compact lost");
            check(Arrays.equals(AndroidInsideProtocol.encode(opened),packet(12,1,PUBLIC,COMPONENT,0,0)),"URL bytes rewritten");
            check(Boolean.FALSE.equals(field(url(0),"compact")),"raw opt-in ignored");
            for(Action action:new Action[]{Action.OPEN,Action.OPEN_ZLIB}){
                Command old=new Command(STAMP,1,action,TARGET,0,0,GEOMETRY,0,0,0,false);
                check(Arrays.equals(AndroidInsideProtocol.encode(old),packet(action.wire,0,null,COMPONENT,0,0)),"legacy open bytes changed");
                check(ANDROID_CAPS()==127,"legacy capability changed");}
            decodeDenied(packet(12,2,PUBLIC,COMPONENT,0,0));decodeDenied(packet(12,0,"",COMPONENT,0,0));
            decodeDenied(packet(12,0,PUBLIC,COMPONENT,42,7));decodeDenied(packet(12,0,PUBLIC,"notion.id/notion.local.id.MainActivity",0,0));
            decodeDenied(packet(12,0,"file:///public",COMPONENT,0,0));
            byte[] good=packet(12,0,PUBLIC,COMPONENT,0,0);decodeDenied(Arrays.copyOf(good,good.length+1));decodeDenied(Arrays.copyOf(good,good.length-1));
            good[good.length-1]=(byte)255;decodeDenied(good);break;
        case "uri":
            int at=0;for(String line:Files.readAllLines(Paths.get(args[1]),StandardCharsets.UTF_8)){
                String[] parts=line.split("\t",-1);String value=new String(Base64.getDecoder().decode(parts[2]),StandardCharsets.UTF_8);boolean valid=parts[1].equals("true");
                try{String accepted=validate(value);check(valid,"invalid vector admitted:"+at);check(accepted.equals(value),"public vector rewritten:"+at);}
                catch(IllegalArgumentException expected){check(!valid,"valid public vector refused:"+at);}at++;}
            String prefix="https://example.test/";StringBuilder edge=new StringBuilder(prefix);while(edge.length()<2048)edge.append('a');
            check(validate(edge.toString()).equals(edge.toString()),"2048 byte boundary refused");
            try{validate(edge+"a");throw new AssertionError("oversize URI admitted");}catch(IllegalArgumentException expected){}
            try{validate(null);throw new AssertionError("null URI admitted");}catch(IllegalArgumentException expected){}break;
        case "launch":
            AndroidInsideDisplay display=new AndroidInsideDisplay(TARGET);TaskObservation observed=launch(display,PUBLIC);
            check(display.starts==1&&display.guards>0&&observed.task.taskId==42,"own launch/claim missing");
            check(Intent.ACTION_VIEW.equals(display.sent.getAction())&&PUBLIC.equals(display.sent.getDataString()),"actual Display did not use VIEW URI helper");
            check(COMPONENT.equals(display.sent.getComponent().flattenToString()),"fixed component changed");
            check(display.sent.getFlags()==(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_MULTIPLE_TASK),"new-task flags widened");
            check(display.options.displayId==7,"own VD not selected");legacy(new AndroidInsideDisplay(TARGET));break;
        case "guards":
            AndroidInsideDisplay conflict=new AndroidInsideDisplay(TARGET);
            conflict.before=Collections.singletonList(new AndroidInsideTargetGuard.TaskRecord(131,0,TARGET.uid,COMPONENT,COMPONENT));
            try{launch(conflict,PUBLIC);throw new AssertionError("existing task adopted");}catch(AndroidInsideTargetGuard.Refused expected){check(expected.reason==AndroidInsideTargetGuard.Reason.TASK_CONFLICT,"conflict refusal changed");}check(conflict.starts==0,"conflicting task reached Android");
            AndroidInsideDisplay changed=new AndroidInsideDisplay(TARGET);changed.current=AndroidInsideDisplay.descriptorFor(TARGET,"/data/app/changed/base.apk");
            try{launch(changed,PUBLIC);throw new AssertionError("changed descriptor launched");}catch(AndroidInsideTargetGuard.Refused expected){check(expected.reason==AndroidInsideTargetGuard.Reason.TARGET_CHANGED,"descriptor refusal changed");}check(changed.starts==0,"changed PM reached Android");
            AndroidInsideDisplay generic=new AndroidInsideDisplay(new Target("notion.id/notion.local.id.MainActivity",10347));
            try{launch(generic,PUBLIC);throw new AssertionError("generic URL action admitted");}catch(IllegalArgumentException expected){}check(generic.starts==0,"generic app URI reached Android");
            AndroidInsideDisplay invalid=new AndroidInsideDisplay(TARGET);try{launch(invalid,"file:///public");throw new AssertionError("invalid URI launched");}catch(IllegalArgumentException expected){}check(invalid.starts==0,"invalid URI reached Android");break;
        case "policy":
            Command command=url(1);AndroidInsideBrokerPolicy policy=new AndroidInsideBrokerPolicy("session-1",1,10330,10330,55,99,Collections.singleton(30));
            policy.accept(command,TARGET,null);check(policy.status()==AndroidInsideBrokerPolicy.Status.OPENING,"URL bypassed opening state");
            TaskLease lease=new TaskLease(STAMP,TARGET,42,7);policy.opened(new TaskObservation(lease,TARGET.uid,true,true,false),GEOMETRY);
            check(policy.status()==AndroidInsideBrokerPolicy.Status.ACTIVE&&policy.task().same(lease),"URL did not acquire normal lease");
            try{policy.accept(command,TARGET,new TaskObservation(lease,TARGET.uid,true,true,true));throw new AssertionError("second open adopted lease");}catch(AndroidInsideBrokerPolicy.Rejected expected){}break;
        default:throw new AssertionError("unknown fixture case");}
        System.out.println("PASS initial URL case="+args[0]);
    }
    static int ANDROID_CAPS(){return AndroidInsideProtocol.REQUIRED_CAPABILITIES;}
    static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
}
