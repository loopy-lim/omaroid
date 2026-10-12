package dev.loopy.desktop;

import java.io.*;import java.nio.ByteBuffer;import java.util.*;import java.util.concurrent.*;
import android.system.*;import android.view.*;
import dev.loopy.desktop.AndroidInsideProtocol.*;import dev.loopy.desktop.AndroidInsideWire.*;
import dev.loopy.desktop.AndroidInsideWire.Reader;import dev.loopy.desktop.AndroidInsideWire.Writer;

/** Real actor/wire/input bodies; controlled OS, PM/display/focus metadata and injection endpoint. */
public final class AndroidInsideFramePacingTests {
    static final Stamp STAMP=new Stamp("session-1","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1);
    static final Target TARGET=new Target("org.example/org.example.Main",10123);
    static final Geometry G=new Geometry(1,256,256,160),G2=new Geometry(2,320,256,160);
    static final TaskLease LEASE=new TaskLease(STAMP,TARGET,42,7);
    static Command command(long sequence,Action action,boolean pressed,int code,Geometry g) {
        boolean pointer=action==Action.POINTER_BUTTON||action==Action.POINTER_MOVE;
        return new Command(STAMP,sequence,action,TARGET,action.opens()?0:42,action.opens()?0:7,g,
            pointer?10:0,pointer?10:0,code,pressed);
    }
    static byte[] packet(Command command)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();new Writer(b).command(command);return b.toByteArray();}
    static byte[] release(Frame frame)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();new Writer(b).release(new FrameRelease(frame.task,frame.geometry,frame.sequence));return b.toByteArray();}
    static byte[] response(Message message)throws Exception{ByteArrayOutputStream b=new ByteArrayOutputStream();new Writer(b).response(message);return b.toByteArray();}
    static void check(boolean value,String fixed){if(!value)throw new AssertionError(fixed);}

    public static final class Env {
        public static volatile Env current;
        public volatile long now=100,birth=99,dev=1,ino=2;
        public volatile int peerUid=10330,peerPid=55;
        public volatile boolean gate,eof,fdClosed,providerClosed,prior,foreignFocus,removeFails,upFails,failWrites,twoFrames,scripted,pollFaultArmed,pollFaultTriggered;
        public volatile int captureCalls,noAcquireCalls,keyDown,keyUp,mouseDown,mouseUp,otherInputs,upAttempts,writeAttempts;
        public volatile int writeAttemptsAtPollFault=-1;
        public final CountDownLatch partial=new CountDownLatch(1),applied=new CountDownLatch(1),resizeApplied=new CountDownLatch(1),taskRemoval=new CountDownLatch(1);
        final ArrayDeque<byte[]> incoming=new ArrayDeque<>();int readOffset,packetStart;
        final ByteArrayOutputStream outgoing=new ByteArrayOutputStream();
        final List<Message> messages=new ArrayList<>();final List<byte[]> completeBytes=new ArrayList<>();
        final Map<Long,Message> offeredFrames=new HashMap<>();final List<Integer> transportTypes=new ArrayList<>();
        final String mode;Frame lastFrame;boolean autoRelease=true;int frames;
        Env(String mode){this.mode=mode;current=this;}
        synchronized void offered(Message result){if(result!=null)offeredFrames.put(result.frame.sequence,result);}
        public StructStat stat(){StructStat s=new StructStat();s.st_dev=dev;s.st_ino=ino;s.st_mode=49152;return s;}
        synchronized void enqueue(byte[] bytes){incoming.add(bytes);notifyAll();}
        void enqueue(Command command)throws Exception{enqueue(packet(command));}
        void init(){} // Actual response completion drives the same one-command client pacing.
        synchronized void permit(){gate=true;notifyAll();}
        public synchronized int read(byte[] bytes,int offset,int count)throws ErrnoException{
            if(incoming.isEmpty()){if(eof)return 0;throw new ErrnoException("read",OsConstants.EAGAIN);}
            byte[] next=incoming.peek();int n=Math.min(count,next.length-readOffset);System.arraycopy(next,readOffset,bytes,offset,n);readOffset+=n;
            if(readOffset==next.length){incoming.remove();readOffset=0;}return n;
        }
        private int framePayloadStart(byte[] bytes){
            if(bytes.length-packetStart<12)return -1;
            int type=bytes[packetStart+9]&255;if(type!=4&&type!=7)return -1;
            return packetStart+12+(((bytes[packetStart+10]&255)<<8)|(bytes[packetStart+11]&255));
        }
        public synchronized int write(byte[] bytes,int offset,int count)throws ErrnoException{
            writeAttempts++;if(fdClosed||failWrites)throw new ErrnoException("write",32);
            if(scripted&&writeAttempts%11==0)throw new ErrnoException("write",OsConstants.EINTR);
            if(scripted&&writeAttempts%7==0)throw new ErrnoException("write",OsConstants.EAGAIN);
            byte[] old=outgoing.toByteArray();int payload=framePayloadStart(old);
            if(!gate&&frames>=1&&payload>=0&&old.length>=payload+32){partial.countDown();throw new ErrnoException("write",OsConstants.EAGAIN);}
            int n=Math.min(count,scripted?(writeAttempts%3==0?1:1024):4096);
            if(!gate&&frames>=1&&payload>=0)n=Math.min(n,Math.max(1,payload+32-old.length));
            outgoing.write(bytes,offset,n);byte[] all=outgoing.toByteArray();payload=framePayloadStart(all);
            if(!gate&&frames>=1&&payload>=0&&all.length>=payload+32)partial.countDown();
            if(all.length-packetStart>=4){
                int size=ByteBuffer.wrap(all,packetStart,4).getInt();
                if(all.length-packetStart==size+4){
                    byte[] complete=Arrays.copyOfRange(all,packetStart,all.length);packetStart=all.length;
                    try {Message message=new Reader(new ByteArrayInputStream(complete)).readResponse();messages.add(message);completeBytes.add(complete);transportTypes.add(complete[9]&255);completed(message);}
                    catch(Exception invalid){throw new ErrnoException("fixed-fixture-decode",22);}
                }else check(all.length-packetStart<size+4,"packet stream was interleaved");
            }
            notifyAll();return n;
        }
        private void completed(Message message)throws Exception{
            if(message.type==Type.HELLO)enqueue(command(1,mode.equals("bytes-zlib")?Action.OPEN_ZLIB:Action.OPEN,false,0,G));
            else if(message.type==Type.OPENED)enqueue(command(2,Action.FOCUS,true,0,G));
            else if(message.type==Type.FRAME){
                frames++;lastFrame=message.frame;if(autoRelease)enqueue(release(message.frame)); // queued during final Os.write, before flush
                if(frames==2&&(mode.equals("final")||mode.startsWith("bytes")))enqueue(command(3,Action.CLOSE,false,0,G));
                else if(mode.equals("resize")&&frames==3)enqueue(command(5,Action.CLOSE,false,0,G2));
            }else if(message.type==Type.ACK){
                if(message.requestSequence==2&&(mode.equals("pollerr")||mode.equals("pollexception")))pollFaultArmed=true;
                else if(message.requestSequence==3){
                    if(mode.equals("key"))enqueue(command(4,Action.KEY,false,30,G));
                    else if(mode.equals("pointer"))enqueue(command(4,Action.POINTER_BUTTON,false,1,G));
                    else if(mode.equals("resize"))enqueue(command(4,Action.FOCUS,true,0,G2));
                }else if(message.requestSequence==4&&(mode.equals("key")||mode.equals("pointer")))enqueue(command(5,Action.CLOSE,false,0,G));
            }
        }
        public synchronized int poll(StructPollfd[] descriptors,int timeout)throws ErrnoException{
            StructPollfd p=descriptors[0];
            if(pollFaultArmed&&!pollFaultTriggered){
                check((p.events&OsConstants.POLLOUT)==0,"poll fault fixture did not reach idle writer after ACK2");
                pollFaultTriggered=true;writeAttemptsAtPollFault=writeAttempts;
                if(mode.equals("pollexception"))throw new ErrnoException("poll",5);
                p.revents=(short)OsConstants.POLLERR;return 1;
            }
            boolean readable=!incoming.isEmpty()||eof;
            byte[] all=outgoing.toByteArray();int payload=framePayloadStart(all);boolean writable=gate||frames==0||payload<0||all.length<payload+32;
            p.revents=(short)(((p.events&OsConstants.POLLIN)!=0&&readable?OsConstants.POLLIN:0)
                |((p.events&OsConstants.POLLOUT)!=0&&writable?OsConstants.POLLOUT:0));
            if(p.revents==0)try{wait(Math.min(timeout,2));}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            return p.revents==0?0:1;
        }
        public synchronized void closed(){fdClosed=true;notifyAll();}
        public synchronized boolean inject(InputEvent event,int mode,int uid){
            check(mode==1&&uid==TARGET.uid&&event.displayId==7,"targeted three-argument input authority changed");
            boolean up=event instanceof KeyEvent?((KeyEvent)event).action==KeyEvent.ACTION_UP:
                ((MotionEvent)event).action==MotionEvent.ACTION_UP||((MotionEvent)event).action==MotionEvent.ACTION_BUTTON_RELEASE;
            if(up){upAttempts++;if(upFails)return false;}
            if(event instanceof KeyEvent){if(up)keyUp++;else{keyDown++;applied.countDown();}}
            else {int action=((MotionEvent)event).action;if(action==MotionEvent.ACTION_DOWN){mouseDown++;applied.countDown();}
                else if(action==MotionEvent.ACTION_UP)mouseUp++;else if(action==MotionEvent.ACTION_HOVER_MOVE)otherInputs++;}
            notifyAll();return true;
        }
        synchronized boolean has(Type type){for(Message row:messages)if(row.type==type)return true;return false;}
        synchronized int index(Type type,long sequence){for(int i=0;i<messages.size();i++){Message row=messages.get(i);if(row.type==type&&(sequence==0||row.requestSequence==sequence))return i;}return -1;}
        synchronized int frameIndex(long sequence){for(int i=0;i<messages.size();i++){Message row=messages.get(i);if(row.frame!=null&&row.frame.sequence==sequence)return i;}return -1;}
    }

    static final class Trial implements AutoCloseable {
        final Env env;final AndroidInsideShell shell;
        Trial(String mode)throws Exception{env=new Env(mode);env.init();shell=new AndroidInsideShell().start();}
        void partial()throws Exception{check(env.partial.await(2,TimeUnit.SECONDS),"real frame prefix did not reach EAGAIN gate");}
        void finished()throws Exception{shell.join(2000);check(shell.finished(),"actual actor did not terminate");}
        public void close()throws Exception{env.permit();shell.join(500);if(!shell.finished()){shell.stopActor();shell.join(2000);}check(shell.finished(),"fixture retained actor after finally");check(env.fdClosed,"owned FD not retired");}
    }
    static void input(String mode)throws Exception{
        try(Trial t=new Trial(mode)){
            t.partial();t.env.enqueue(command(3,mode.equals("key")?Action.KEY:Action.POINTER_BUTTON,true,mode.equals("key")?30:1,G));
            check(t.env.applied.await(500,TimeUnit.MILLISECONDS),"current lease input waited for full FRAME emission");
            check(t.env.frames==1&&!t.env.gate,"input only applied after active frame completion");
            t.env.permit();t.finished();check(t.shell.cleanup()&&!t.shell.quarantined(),"balanced input cleanup failed");
            check(t.env.frameIndex(2)<t.env.index(Type.ACK,3),"ACK interleaved into FRAME");
            check(mode.equals("key")?t.env.keyDown==1&&t.env.keyUp==1:t.env.mouseDown==1&&t.env.mouseUp==1,"actual DOWN/UP balance changed");
        }
    }
    static void early()throws Exception{
        try(Trial t=new Trial("early")){t.partial();t.env.autoRelease=false;t.env.enqueue(release(new Frame(LEASE,G,2,1024,262144,1)));
            t.shell.join(500);check(t.shell.finished(),"early LIA was not rejected during partial FRAME");
            check(t.env.frames==1&&!t.env.has(Type.CLOSED),"early release produced successful retirement");check(t.shell.cleanup(),"early release lost owned cleanup");}
    }
    static void finalByte(String mode)throws Exception{
        try(Trial t=new Trial(mode)){t.env.scripted=mode.startsWith("bytes");t.partial();t.env.permit();t.finished();
            check(t.env.has(Type.CLOSED)&&t.shell.cleanup()&&!t.shell.quarantined(),"final-byte LIA incorrectly refused before flush");
            check(t.env.frames==2&&t.env.captureCalls>0,"pending frame slot changed");
            for(int i=0;i<t.env.messages.size();i++){Message row=t.env.messages.get(i);Message original=row.type==Type.FRAME?t.env.offeredFrames.get(row.frame.sequence):row;
                if(row.type==Type.FRAME)check(original!=null,"actual delivery payload witness missing");
                if(row.type==Type.FRAME&&mode.equals("bytes-zlib"))check(t.env.transportTypes.get(i)==7&&original.type==Type.FRAME_ZLIB,"zlib positive fixture silently fell back to FRAME4");
                check(Arrays.equals(t.env.completeBytes.get(i),response(original)),"actual packet bytes changed after short/retry writes");}
        }
    }
    static void reservation()throws Exception{
        try(Trial t=new Trial("reservation")){t.partial();t.env.enqueue(command(3,Action.KEY,true,30,G));
            check(t.env.applied.await(500,TimeUnit.MILLISECONDS),"first command blocked before reply-reservation check");
            t.env.enqueue(command(4,Action.POINTER_MOVE,false,0,G));t.shell.join(500);
            check(t.shell.finished()&&t.env.otherInputs==0,"second undelivered reply grew actor queue");
            check(t.env.keyDown==1&&t.env.keyUp==1&&t.shell.cleanup(),"pending reply failure lost DOWN retirement");}
    }
    static void resize()throws Exception{
        try(Trial t=new Trial("resize")){t.env.twoFrames=true;t.partial();t.env.enqueue(command(3,Action.RESIZE,false,0,G2));
            check(t.env.resizeApplied.await(500,TimeUnit.MILLISECONDS),"resize waited for full old FRAME");t.env.permit();t.finished();
            int frame2=t.env.frameIndex(2),ack=t.env.index(Type.ACK,3);check(frame2>=0&&ack>frame2,"old FRAME/resize ACK order changed");
            check(t.env.messages.get(frame2).frame.geometry.same(G),"partial old FRAME acquired new geometry");
            check(t.env.frames==3&&t.env.lastFrame.geometry.same(G2),"new epoch frame was acquired before old frame retirement");
            check(t.shell.cleanup()&&t.env.has(Type.CLOSED),"resize old-frame LIA cleanup failed");}
    }
    static void closeFrame()throws Exception{
        try(Trial t=new Trial("close")){t.partial();t.env.enqueue(command(3,Action.CLOSE,false,0,G));
            check(t.env.taskRemoval.await(500,TimeUnit.MILLISECONDS),"CLOSE waited for full active FRAME");
            check(!t.env.has(Type.CLOSED),"CLOSED appeared before old FRAME/LIA");t.env.permit();t.finished();
            check(t.env.frames==2&&t.env.has(Type.CLOSED)&&t.shell.cleanup(),"exact old FRAME/LIA did not complete CLOSE");}
    }
    static void abort(String mode)throws Exception{
        try(Trial t=new Trial(mode)){t.partial();if(mode.equals("eof"))t.env.eof=true;else t.shell.stopActor();
            t.shell.join(500);check(t.shell.finished(),"EOF or STOP waited for frame gate");
            check(t.env.frames==1&&!t.env.has(Type.CLOSED)&&t.shell.cleanup(),"disconnected partial FRAME claimed successful CLOSED");}
    }
    static void transport()throws Exception{
        for(int kind=0;kind<4;kind++)try(Trial t=new Trial("transport")){t.partial();
            if(kind==0)t.env.ino++;else if(kind==1)t.env.peerUid++;else if(kind==2){t.env.birth++;t.env.now+=9;}else t.env.now+=3001;
            t.shell.join(500);check(t.shell.finished(),"FD/peer/birth/deadline guard did not stop partial packet");
            check(t.env.frames==1&&t.env.keyDown==0&&!t.env.has(Type.CLOSED),"transport failure appended complete response");}
    }
    static void authority()throws Exception{
        for(int kind=0;kind<6;kind++)try(Trial t=new Trial("authority")){t.partial();Command c;
            if(kind==0)c=new Command(STAMP,3,Action.KEY,new Target(TARGET.component,10124),42,7,G,0,0,30,true);
            else if(kind==1)c=new Command(STAMP,3,Action.KEY,TARGET,43,7,G,0,0,30,true);
            else if(kind==2)c=new Command(STAMP,3,Action.KEY,TARGET,42,8,G,0,0,30,true);
            else if(kind==3)c=command(3,Action.KEY,true,30,G2);
            else if(kind==4)c=command(4,Action.KEY,true,30,G);
            else c=command(3,Action.KEY,true,31,G);
            t.env.enqueue(c);t.env.permit();t.finished();check(t.env.keyDown==0&&t.shell.cleanup(),"actual policy admitted foreign/stale/unsupported input");}
        try(Trial t=new Trial("authority")){t.partial();t.env.foreignFocus=true;t.env.enqueue(command(3,Action.KEY,true,30,G));t.env.permit();t.finished();
            check(t.env.keyDown==0&&t.shell.cleanup(),"foreign focus granted input");}
    }
    static void prior()throws Exception{
        Env e=new Env("prior");e.prior=true;e.init();AndroidInsideShell s=new AndroidInsideShell().start();
        try{s.join(1500);check(s.finished()&&s.cleanup()&&e.frames==0&&e.keyDown==0,"real ticket did not refuse prior task");
            check(e.has(Type.ERROR),"prior task refusal lost typed response");}
        finally{s.stopActor();s.join(1000);check(s.finished()&&e.fdClosed,"prior fixture cleanup incomplete");}
    }
    static void retirement()throws Exception{
        for(boolean failUp:new boolean[]{false,true})try(Trial t=new Trial("retirement")){t.partial();t.env.enqueue(command(3,Action.KEY,true,30,G));
            check(t.env.applied.await(500,TimeUnit.MILLISECONDS),"DOWN did not apply before transport failure");
            t.env.upFails=failUp;t.env.failWrites=true;t.shell.join(1000);check(t.shell.finished(),"transport failure retained actor");
            check(t.env.upAttempts>=1,"held DOWN obligation was discarded");
            check(failUp?t.shell.quarantined()&&!t.shell.cleanup():!t.shell.quarantined()&&t.shell.cleanup()&&t.env.keyUp==1,
                "failed targeted UP was not quarantined");}
        try(Trial t=new Trial("retirement")){t.partial();t.env.removeFails=true;t.env.eof=true;t.env.permit();t.finished();
            check(t.shell.quarantined()&&!t.shell.cleanup(),"failed owned task removal was reused");}
    }
    static void idlePollFailure(String mode)throws Exception{
        try(Trial t=new Trial(mode)){t.finished();
            check(t.env.pollFaultTriggered&&t.env.index(Type.ACK,2)>=0,"fixture missed actual completed focus ACK before poll fault");
            check(t.env.writeAttemptsAtPollFault==t.env.writeAttempts,"known poll I/O failure permitted a new write after idle ACK");
            check(!t.env.has(Type.ERROR)&&!t.env.has(Type.CLOSED)&&t.env.frames==0,"poll failure appended another response");
            check(t.shell.cleanup()&&!t.shell.quarantined()&&t.env.fdClosed&&t.env.providerClosed,"poll fault did not retire the owned actor and FD");}
    }
    public static void main(String[] args)throws Exception{
        switch(args[0]){
            case "key":case "pointer":input(args[0]);break;case "early":early();break;
            case "final":case "bytes":case "bytes-zlib":finalByte(args[0]);break;case "reservation":reservation();break;
            case "resize":resize();break;case "close":closeFrame();break;case "eof":case "stop":abort(args[0]);break;
            case "transport":transport();break;case "authority":authority();break;case "prior":prior();break;
            case "pollerr":case "pollexception":idlePollFailure(args[0]);break;
            case "retirement":retirement();break;default:throw new AssertionError("unknown public fixture case");
        }
        System.out.println("PASS actual Connection frame-pacing case="+args[0]);
    }
}
