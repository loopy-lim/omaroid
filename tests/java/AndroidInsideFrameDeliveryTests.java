package dev.loopy.desktop;
import java.io.IOException;
import java.util.Set;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;

/** Revalidation is after payload preparation; a stale/failed witness offers no borrowed frame. */
public final class AndroidInsideFrameDeliveryTests {
    static final Stamp S=new Stamp("token-1","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1);
    static final Target T=new Target("org.example/.Main",10123);
    static final Geometry G=new Geometry(1,256,256,160);
    static final TaskLease L=new TaskLease(S,T,42,7);
    static final TaskObservation O=new TaskObservation(L,T.uid,true,true,true);
    static final Frame FRAME=new Frame(L,G,1,1024,262144,1);
    static int checks;
    public static void main(String[] ignored) throws Exception {
        AndroidInsideBrokerPolicy policy=opened(); int[] observations={0};
        Message packet=AndroidInsideFrameDelivery.offer(policy,FRAME,new byte[262144],true,()->{observations[0]++; return O;});
        check(packet!=null && observations[0]==1 && policy.pendingFrame()==FRAME,"exact fresh witness was not committed");
        check(policy.releaseFrame(new FrameRelease(L,G,1)),"release identity changed");
        TaskObservation replaced=new TaskObservation(new TaskLease(S,T,43,7),T.uid,true,true,true);
        policy=opened();
        check(AndroidInsideFrameDelivery.offer(policy,FRAME,new byte[262144],true,()->replaced)==null && policy.pendingFrame()==null,"stale task borrowed a frame");
        policy=opened();
        TaskObservation foreign=new TaskObservation(L,10124,true,true,true);
        check(AndroidInsideFrameDelivery.offer(policy,FRAME,new byte[262144],true,()->foreign)==null && policy.pendingFrame()==null,"foreign top borrowed a frame");
        policy=opened(); final AndroidInsideBrokerPolicy failed=policy;
        try { AndroidInsideFrameDelivery.offer(failed,FRAME,new byte[262144],true,()->{throw new IOException("public witness refusal");}); throw new AssertionError("guard failure ignored"); }
        catch(IOException expected){check(failed.pendingFrame()==null,"guard failure reserved a borrowed frame");}
        policy=opened(); observations[0]=0;
        Message legacy=AndroidInsideFrameDelivery.offer(policy,FRAME,new byte[262144],false,()->{observations[0]++;return O;});
        check(legacy.type==Type.FRAME && observations[0]==1,"legacy ownership witness missing");
        System.out.println("PASS inside frame delivery: "+checks+" assertions");
    }
    static AndroidInsideBrokerPolicy opened() throws Exception {
        AndroidInsideBrokerPolicy policy=new AndroidInsideBrokerPolicy("token-1",1,10330,10330,55,123,Set.of(30));
        policy.accept(new Command(S,1,Action.OPEN,T,0,0,G,0,0,0,false),T,null);policy.opened(O,G);return policy;
    }
    static void check(boolean value,String reason){checks++;if(!value)throw new AssertionError(reason);}
}
