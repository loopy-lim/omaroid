"""Large raw response through the actual Connection, Wire, Input and SendGuard.

Reuses pinned executed pacing doubles without changing those fixture files.
Controlled identity/poll costs expose avoidable scheduling work; these are
behavioral virtual-clock tests, never a claim about a device's failure cause.
"""
from pathlib import Path
import hashlib
import importlib.util
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JAVA = ROOT / 'android/src/dev/loopy/desktop'
JDK = Path('/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin')
BASE_PY_SHA = '7228cea54afbf58289b73a0240204ecbef37ad4b5fcea0302409d089d38850c0'
BASE_JAVA_SHA = '56b7a08268e07c543d17bc11dc31437870dcbc45dab7f6fa3c5705e9f6e664a3'
OLD = 'AndroidInsideFramePacingTests'
NEW = 'AndroidInsideRawDeliveryTests'


def pinned(path, expected):
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected: raise AssertionError('executed fixture pin changed')
    return raw.decode()


def once(source, old, new):
    if source.count(old) != 1: raise AssertionError('ambiguous raw fixture adaptation')
    return source.replace(old, new)


RAW_ENV = '''
        int birthChecks,rawPacketEnd=-1,rawFrameElapsed;boolean rawFramePacket,identityFault;
        long rawFrameStarted;
        long observeBirth(){birthChecks++;if(mode.equals("raw-budget"))now+=7;return birth;}
        Geometry initialGeometry(){return mode.startsWith("raw-")?LARGE:G;}
        int frameLimit(){return mode.startsWith("raw-")?1:twoFrames?3:2;}
        private synchronized int rawWrite(byte[] bytes,int offset,int count)throws ErrnoException{
            writeAttempts++;if(fdClosed||failWrites)throw new ErrnoException("write",32);
            if(rawPacketEnd<0){
                check(offset==0&&count>=12,"raw fixture lost actual packet prefix");
                rawPacketEnd=outgoing.size()+ByteBuffer.wrap(bytes,offset,4).getInt()+4;
                rawFramePacket=(bytes[offset+9]&255)==4;if(rawFramePacket)rawFrameStarted=now;
            }
            int n=Math.min(count,65536);outgoing.write(bytes,offset,n);
            check(outgoing.size()<=rawPacketEnd,"raw response bytes interleaved");
            if(rawFramePacket&&!identityFault&&mode.equals("raw-death")&&outgoing.size()-packetStart>1048576){
                identityFault=true;birth++;now+=9;
            }
            if(outgoing.size()==rawPacketEnd){
                byte[] all=outgoing.toByteArray(),complete=Arrays.copyOfRange(all,packetStart,all.length);
                packetStart=all.length;boolean frame=rawFramePacket;rawPacketEnd=-1;rawFramePacket=false;
                try {Message row=new Reader(new ByteArrayInputStream(complete)).readResponse();
                    messages.add(row);completeBytes.add(complete);transportTypes.add(complete[9]&255);completed(row);}
                catch(Exception invalid){throw new ErrnoException("fixed-fixture-decode",22);}
                if(frame){rawFrameElapsed=(int)(now-rawFrameStarted);
                    if(mode.equals("raw-final")){identityFault=true;birth++;now+=9;}}
            }
            notifyAll();return n;
        }
'''

RAW_CASES = '''
    static void raw(String mode)throws Exception{
        try(Trial t=new Trial(mode)){t.finished();
            check(t.env.keyDown==1&&t.env.keyUp==1,"raw delivery lost held input retirement");
            check(t.shell.cleanup()&&!t.shell.quarantined()&&t.env.fdClosed,"raw delivery lost owned cleanup");
            if(mode.equals("raw-budget")){
                check(t.env.frames==1&&t.env.has(Type.CLOSED),"writable 15.99MB raw response exhausted the existing send budget");
                check(t.env.rawFrameElapsed<3000,"raw frame completed outside packet budget");
                int i=t.env.frameIndex(1);Message original=t.env.offeredFrames.get(1L);
                check(i>=0&&t.env.transportTypes.get(i)==4&&original!=null&&original.type==Type.FRAME,"large raw fixture used another transport");
                check(original.pixels.length==2512*1592*4&&Arrays.equals(t.env.completeBytes.get(i),response(original)),"large raw wire bytes changed");
            }else{
                check(t.env.identityFault&&!t.env.has(Type.CLOSED),"raw identity fault became successful closure");
                check(mode.equals("raw-death")?t.env.frames==0:t.env.frames==1&&t.shell.sentFrame()==null,
                    "raw full identity boundary admitted an invalid frame reservation");
            }
        }
    }
'''


class RawDeliveryTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        baseline = ROOT / 'tests/test_inside_frame_pacing.py'; pinned(baseline, BASE_PY_SHA)
        spec = importlib.util.spec_from_file_location('pinned_pacing_fixture', baseline)
        fixture = importlib.util.module_from_spec(spec); spec.loader.exec_module(fixture)
        sources = []
        def save(path, source):
            dest = cls.directory / path; dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_text(source.replace(OLD, NEW)); sources.append(str(dest))
        for path, source in fixture.STUBS.items(): save(path, source)
        shell = (JAVA / 'AndroidInsideShell.java').read_text()
        prefix = once(fixture.SHELL_PREFIX, 'return '+OLD+'.Env.current.birth;', 'return '+OLD+'.Env.current.observeBirth();')
        prefix += ' Frame sentFrame(){return connection.sentFrame;}\n'
        save('dev/loopy/desktop/AndroidInsideShell.java', prefix + fixture.block(shell, 'enum Stage') + '\n'
            + fixture.block(shell, 'static String failureCode(Throwable failure)') + '\n'
            + fixture.block(shell, 'static String failureLine(Stage stage, Throwable failure, long sequence)') + '\n'
            + fixture.block(shell, 'private void quarantine(Connection failed)') + '\n'
            + fixture.block(shell, 'private final class Connection') + '\n}\n')
        display = (JAVA / 'AndroidInsideDisplay.java').read_text()
        codes = display[display.index('    private static final java.util.Set<String> FIXED_CODES'):
                        display.index('    /** Carries a constructor-validated constant')]
        prefix = once(fixture.DISPLAY_PREFIX, '(env.twoFrames?3:2)', 'env.frameLimit()')
        save('dev/loopy/desktop/AndroidInsideDisplay.java', prefix + codes
            + fixture.block(display, 'static final class FixedFailure extends Exception') + '\n'
            + fixture.block(display, 'static void check(boolean allowed, String fixedCode)') + '\n}\n')
        delivery = (JAVA / 'AndroidInsideFrameDelivery.java').read_text()
        save('dev/loopy/desktop/AndroidInsideFrameDeliveryActual.java', delivery.replace('AndroidInsideFrameDelivery', 'AndroidInsideFrameDeliveryActual'))
        save('dev/loopy/desktop/AndroidInsideFrameDelivery.java', '''package dev.loopy.desktop;
import dev.loopy.desktop.AndroidInsideProtocol.*;import dev.loopy.desktop.AndroidInsideWire.Message;
public final class AndroidInsideFrameDelivery {
 public interface Witness{TaskObservation observe()throws Exception;}
 public static Message offer(AndroidInsideBrokerPolicy p,Frame f,byte[] b,boolean c,Witness w)throws Exception{
  Message result=AndroidInsideFrameDeliveryActual.offer(p,f,b,c,w::observe);
  AndroidInsideRawDeliveryTests.Env.current.offered(result);return result;}
}''')
        source = pinned(ROOT / 'tests/java/AndroidInsideFramePacingTests.java', BASE_JAVA_SHA)
        source = once(source, '    static final TaskLease LEASE=', '    static final Geometry LARGE=new Geometry(1,2512,1592,320);\n    static final TaskLease LEASE=')
        source = once(source, '        final String mode;', RAW_ENV + '\n        final String mode;')
        signature = '        public synchronized int write(byte[] bytes,int offset,int count)throws ErrnoException{\n'
        source = once(source, signature, signature + '            if(mode.startsWith("raw-"))return rawWrite(bytes,offset,count);\n')
        source = once(source, 'Action.OPEN,false,0,G));', 'Action.OPEN,false,0,initialGeometry()));')
        source = once(source, 'enqueue(command(2,Action.FOCUS,true,0,G));', 'enqueue(command(2,Action.FOCUS,true,0,initialGeometry()));')
        source = once(source, '                if(frames==2&&', '                if(mode.startsWith("raw-"))enqueue(command(4,Action.KEY,false,30,LARGE));\n                else if(frames==2&&')
        source = once(source, '                if(message.requestSequence==2&&', '                if(message.requestSequence==2&&mode.startsWith("raw-"))enqueue(command(3,Action.KEY,true,30,LARGE));\n                else if(message.requestSequence==4&&mode.startsWith("raw-"))enqueue(command(5,Action.CLOSE,false,0,LARGE));\n                else if(message.requestSequence==2&&')
        source = once(source, '            StructPollfd p=descriptors[0];', '            if(mode.startsWith("raw-"))now+=3;\n            StructPollfd p=descriptors[0];')
        source = once(source, '    public static void main(String[] args)', RAW_CASES + '\n    public static void main(String[] args)')
        source = once(source, '        switch(args[0]){', '        switch(args[0]){\n            case "raw-budget":case "raw-death":case "raw-final":raw(args[0]);break;')
        save('dev/loopy/desktop/'+NEW+'.java', source)
        names = ['AndroidInsideUri','AndroidInsideProtocol','AndroidInsideWire','AndroidInsideBrokerPolicy',
                 'AndroidInsideFrameCodec','AndroidInsideSendGuard','AndroidInsidePacketWriter',
                 'AndroidInsideInput','AndroidInsideTargetGuard','AndroidInsideTaskGroup']
        sources += [str(JAVA / (name+'.java')) for name in names]
        result = subprocess.run([str(JDK / 'javac'),'-encoding','UTF-8','--release','8','-d',str(cls.directory),*sources],
                                capture_output=True,text=True,timeout=30)
        if result.returncode: raise AssertionError(result.stderr)

    def exercise(self, case):
        result = subprocess.run([str(JDK / 'java'),'-cp',str(self.directory),'dev.loopy.desktop.'+NEW,case],
                                capture_output=True,text=True,timeout=15)
        self.assertEqual(result.returncode,0,result.stderr)

    def test_writable_large_raw_frame_keeps_packet_budget_and_exact_bytes(self): self.exercise('raw-budget')
    def test_mid_raw_peer_birth_change_refuses_and_retires_held_key(self): self.exercise('raw-death')
    def test_final_raw_peer_birth_change_never_commits_frame_reservation(self): self.exercise('raw-final')


if __name__ == '__main__': unittest.main()
