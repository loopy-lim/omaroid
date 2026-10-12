package dev.loopy.desktop;

import android.content.Context;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** One app-UID loopback RFB peer; fixed pixels and test-generated input only. */
final class RemoteFrameFixture implements AutoCloseable {
    final Path directory;
    final String guestDirectory;
    private final RuntimeSession runtime;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Future<RuntimeResult> process;
    RemoteFrameFixture(Context context) throws Exception {
        String name = "remote-frame-proof-" + UUID.randomUUID();
        directory = SharedFilesProvider.directory(context).toPath().resolve(name);
        Files.createDirectory(directory);
        guestDirectory = "/mnt/shared/" + name;
        Files.write(directory.resolve("server.py"), SCRIPT.getBytes(StandardCharsets.UTF_8));
        runtime = new RuntimeSession(context);
        process = worker.submit(() -> runtime.runPersistent(Arrays.asList("/usr/bin/python3", guestDirectory + "/server.py", guestDirectory)));
    }
    JSONObject await(long timeout, boolean input) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        do {
            Path file = directory.resolve("witness.json");
            if (Files.isRegularFile(file)) {
                JSONObject value = new JSONObject(TextFiles.readString(file));
                if (!input || (value.optBoolean("a_down") && value.optBoolean("a_up")
                        && value.optBoolean("enter_down") && value.optBoolean("enter_up")
                        && value.optBoolean("left_down") && value.optBoolean("left_up"))) return value;
            }
            if (process.isDone()) throw new AssertionError("owned RFB peer stopped: " + process.get().stderr);
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("owned RFB witness timeout");
    }
    @Override public void close() throws Exception {
        runtime.close(); worker.shutdown();
        if (!worker.awaitTermination(10, TimeUnit.SECONDS)) {
            worker.shutdownNow();
            throw new AssertionError("owned RFB worker did not terminate");
        }
        try (java.util.stream.Stream<Path> files = Files.walk(directory)) {
            for (Path path : (Iterable<Path>) files.sorted(java.util.Comparator.reverseOrder())::iterator) Files.delete(path);
        }
    }
    private static final String SCRIPT = String.join("\n",
        "import json, os, pathlib, socket, struct, sys, time",
        "folder=pathlib.Path(sys.argv[1]); witness={'schema':1,'uid':os.getuid(),'pixels_sent':0}",
        "def record():",
        "    path=folder/'witness.new';path.write_text(json.dumps(witness));os.replace(path,folder/'witness.json')",
        "def exact(peer,size):",
        "    data=b''",
        "    while len(data)<size:",
        "        chunk=peer.recv(size-len(data))",
        "        if not chunk:raise EOFError()",
        "        data+=chunk",
        "    return data",
        "server=socket.socket();server.bind(('127.0.0.1',0));server.listen(1);server.settimeout(60)",
        "witness['port']=server.getsockname()[1];record()",
        "peer,_=server.accept();peer.settimeout(30)",
        "with peer:",
        "    peer.sendall(b'RFB 003.008\\n')",
        "    if exact(peer,12)!=b'RFB 003.008\\n':raise ValueError('fixture requires RFB3.8')",
        "    peer.sendall(b'\\x01\\x01')",
        "    if exact(peer,1)!=b'\\x01':raise ValueError('fixture supports loopback none-auth only')",
        "    peer.sendall(struct.pack('>I',0));exact(peer,1)",
        "    width,height=320,240",
        "    fmt=(32,24,0,1,255,255,255,16,8,0)",
        "    name=b'Loopy owned RFB fixture'",
        "    peer.sendall(struct.pack('>HH',width,height)+struct.pack('>BBBBHHHBBBxxx',*fmt)+struct.pack('>I',len(name))+name)",
        "    witness['handshake']=True;record()",
        "    deadline=time.monotonic()+240",
        "    while time.monotonic()<deadline:",
        "        kind=exact(peer,1)[0]",
        "        if kind==0:",
        "            exact(peer,3);fmt=struct.unpack('>BBBBHHHBBBxxx',exact(peer,16))",
        "            if fmt[0] not in (16,32) or not fmt[3]:raise ValueError('unsupported test pixel format')",
        "        elif kind==2:",
        "            count=struct.unpack('>xH',exact(peer,3))[0]",
        "            if count>512:raise ValueError('encoding count')",
        "            exact(peer,count*4)",
        "        elif kind==3:",
        "            exact(peer,9)",
        "            bpp,depth,bigendian,truecolor,rmax,gmax,bmax,rshift,gshift,bshift=fmt",
        "            value=(round(51*rmax/255)<<rshift)|(round(102*gmax/255)<<gshift)|(round(153*bmax/255)<<bshift)",
        "            pixel=value.to_bytes(bpp//8,'big' if bigendian else 'little')",
        "            peer.sendall(struct.pack('>BBH',0,0,1)+struct.pack('>HHHHi',0,0,width,height,0)+pixel*(width*height))",
        "            witness['pixels_sent']+=width*height;record()",
        "        elif kind==4:",
        "            down,key=struct.unpack('>BxxI',exact(peer,7))",
        "            if key in (97,0xff0d):witness[('a' if key==97 else 'enter')+('_down' if down else '_up')]=True;record()",
        "        elif kind==5:",
        "            mask,x,y=struct.unpack('>BHH',exact(peer,5))",
        "            if not (x<width and y<height):raise ValueError('pointer bounds')",
        "            if mask&1:witness['left_down']=True",
        "            elif witness.get('left_down'):witness['left_up']=True",
        "            witness['pointer_last']=[x,y];record()",
        "        elif kind==6:",
        "            count=struct.unpack('>xxxI',exact(peer,7))[0]",
        "            if count>4096:raise ValueError('clipboard size')",
        "            exact(peer,count);witness['clipboard_messages']=witness.get('clipboard_messages',0)+1;record()",
        "        else:raise ValueError('unsupported RFB client message '+str(kind))") + "\n";
}
