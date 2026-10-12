package dev.loopy.desktop;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.Deflater;
import dev.loopy.desktop.AndroidInsideProtocol.*;
import dev.loopy.desktop.AndroidInsideWire.*;
import dev.loopy.desktop.AndroidInsideWire.Reader;
import dev.loopy.desktop.AndroidInsideWire.Writer;

/** Actual codec/wire/policy boundary. Public fixture pixels only, no Android/JNI claim. */
public final class AndroidInsideFrameCodecTests {
    static final Stamp S=new Stamp("token-1","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",1);
    static final Target T=new Target("org.example/.Main",10123);
    static final Geometry G=new Geometry(1,256,256,160);
    static final TaskLease L=new TaskLease(S,T,42,7);
    static final TaskObservation O=new TaskObservation(L,T.uid,true,true,true);
    static int checks;
    public static void main(String[] args) throws Exception {
        byte[] pixels=new byte[256*256*4];
        for(int i=0;i<pixels.length;i+=4){pixels[i]=0x12;pixels[i+1]=0x34;pixels[i+2]=0x56;pixels[i+3]=(byte)0xff;}
        byte[] packed=AndroidInsideFrameCodec.deflate(pixels);
        check(packed!=null && packed.length<pixels.length/20,"structured payload did not shrink");
        check(Arrays.equals(AndroidInsideFrameCodec.inflate(packed,pixels.length),pixels),"pixel changed");
        check(AndroidInsideFrameCodec.deflate(new byte[16])==null,"tiny frames should retain raw ABI");
        byte[] noisy=new byte[pixels.length]; new Random(123).nextBytes(noisy);
        check(AndroidInsideFrameCodec.deflate(noisy)==null,"incompressible frame grew on the wire");
        long[] clock={0};
        check(AndroidInsideFrameCodec.deflate(pixels,()->{long now=clock[0];clock[0]+=30000000;return now;})==null,"expired compression kept consuming the frame");
        clock[0]=1;
        check(AndroidInsideFrameCodec.deflate(pixels,()->clock[0]--)==null,"clock rollback prolonged compression");
        reject(() -> AndroidInsideFrameCodec.inflate(packed,pixels.length-1));
        reject(() -> AndroidInsideFrameCodec.inflate(packed,pixels.length+1));
        reject(() -> AndroidInsideFrameCodec.inflate(Arrays.copyOf(packed,packed.length-1),pixels.length));
        byte[] trailing=Arrays.copyOf(packed,packed.length+1); trailing[trailing.length-1]=1;
        reject(() -> AndroidInsideFrameCodec.inflate(trailing,pixels.length));
        byte[] doubleStream=new byte[packed.length*2]; System.arraycopy(packed,0,doubleStream,0,packed.length); System.arraycopy(packed,0,doubleStream,packed.length,packed.length);
        reject(() -> AndroidInsideFrameCodec.inflate(doubleStream,pixels.length));
        byte[] broken=packed.clone(); broken[broken.length-1]^=1;
        reject(() -> AndroidInsideFrameCodec.inflate(broken,pixels.length));
        reject(() -> AndroidInsideFrameCodec.inflate(packed,0));
        reject(() -> AndroidInsideFrameCodec.inflate(packed,67108865));
        Deflater dictionary=new Deflater(1); byte[] dictionaryBytes;
        try { dictionary.setDictionary(new byte[]{1,2,3}); dictionary.setInput(pixels); dictionary.finish(); byte[] target=new byte[pixels.length]; int n=dictionary.deflate(target); dictionaryBytes=Arrays.copyOf(target,n); }
        finally { dictionary.end(); }
        byte[] fixedDictionary=dictionaryBytes;
        reject(() -> AndroidInsideFrameCodec.inflate(fixedDictionary,pixels.length));
        Frame frame=new Frame(L,G,1,1024,pixels.length,1);
        byte[] compact=encode(Message.frame(frame,pixels,true));
        check(compact[9]==7 && compact.length<pixels.length/20,"opt-in response not compact");
        Message restored=new Reader(new ByteArrayInputStream(compact)).readResponse();
        check(restored.type==Type.FRAME && restored.frame.task.same(L) && restored.frame.sequence==1 && restored.frame.format==1,"restored ownership changed");
        check(Arrays.equals(restored.pixels,pixels),"reader did not restore exact pixels");
        byte[] legacy=encode(Message.frame(frame,pixels));
        check(legacy[9]==4 && Arrays.equals(legacy,encode(Message.frame(frame,pixels,false))),"legacy packet changed");
        check(encode(Message.frame(frame,noisy,true))[9]==4,"raw fallback missing");
        byte[] corrupt=compact.clone(); corrupt[corrupt.length-1]^=1;
        reject(() -> new Reader(new ByteArrayInputStream(corrupt)).readResponse());
        admission();
        Files.write(Path.of(args[0],"java-frame.bin"),compact);
        System.out.println("PASS inside frame codec: "+checks+" assertions");
    }
    static void admission() throws Exception {
        Command legacy=new Command(S,1,Action.OPEN,T,0,0,G,0,0,0,false);
        byte[] bytes=AndroidInsideProtocol.encode(legacy); bytes[5]=11;
        Command open=AndroidInsideProtocol.decode(bytes);
        check(open.action.opens(),"zlib open lost admission identity");
        AndroidInsideBrokerPolicy policy=new AndroidInsideBrokerPolicy("token-1",1,10330,10330,55,123,Set.of(30));
        policy.accept(open,T,null); Message ready=policy.opened(O,G);
        check(ready.type==Type.OPENED && policy.status()==AndroidInsideBrokerPolicy.Status.ACTIVE,"compressed open not committed");
        reject(() -> policy.accept(open,T,null));
        Command focus=new Command(S,2,Action.FOCUS,T,42,7,G,0,0,0,true);
        policy.accept(focus,null,O); policy.committed(O,G,false);
        Frame pending=new Frame(L,G,1,1024,262144,1);
        check(policy.offerFrame(pending,O),"frame rejected after zlib open");
        Command key=new Command(S,3,Action.KEY,T,42,7,G,0,0,30,true);
        policy.accept(key,null,O); policy.committed(O,G,false);
        check(policy.heldKeys()==1,"compression disabled held key obligation");
        check(policy.releaseFrame(new FrameRelease(L,G,1)),"compressed frame retirement changed");
        reject(() -> new Command(S,1,open.action,T,42,7,G,0,0,0,false));
        byte[] stale=bytes.clone(); stale[5]=99; reject(() -> AndroidInsideProtocol.decode(stale));
    }
    static byte[] encode(Message message) throws Exception {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(); new Writer(bytes).response(message); return bytes.toByteArray();
    }
    interface Throwing { void run() throws Exception; }
    static void reject(Throwing body) throws Exception {
        try { body.run(); throw new AssertionError("malformed accepted"); }
        catch(IOException|IllegalArgumentException|AndroidInsideBrokerPolicy.Rejected expected){checks++;}
    }
    static void check(boolean value,String reason){checks++;if(!value)throw new AssertionError(reason);}
}
