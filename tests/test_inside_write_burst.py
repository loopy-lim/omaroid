"""Bounded writable burst through actual Connection, Wire, Input and SendGuard.

Reuses pinned executed pacing doubles without changing those fixture files.
Controlled 14ms poll costs expose scheduling overhead; these are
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
BASE_RAW_SHA = 'c472127fc1985912fd7a22d25a9ac9a9b708fc8af72248fbac0205834c6d53ca'
BASE_JAVA_SHA = '56b7a08268e07c543d17bc11dc31437870dcbc45dab7f6fa3c5705e9f6e664a3'
OLD = 'AndroidInsideFramePacingTests'
NEW = 'AndroidInsideWriteBurstTests'


def pinned(path, expected):
    raw = path.read_bytes()
    if hashlib.sha256(raw).hexdigest() != expected: raise AssertionError('executed fixture pin changed')
    return raw.decode()


def once(source, old, new):
    if source.count(old) != 1: raise AssertionError('ambiguous raw fixture adaptation')
    return source.replace(old, new)


BURST_ENV = '''
        int birthChecks,rawPacketEnd=-1,rawFrameElapsed,pollTurns,writesSincePoll,maxWritesPerTurn;
        int inputQueuedAt,writesUntilInput,eagainCount,eagainPolls;
        boolean rawFramePacket,identityFault,inputQueued,midInputApplied,midInputBeforeFrame,awaitingPoll,hotSpin;
        long rawFrameStarted;
        long observeBirth(){birthChecks++;return birth;}
        Geometry initialGeometry(){return mode.startsWith("burst-")?LARGE:G;}
        int frameLimit(){return mode.startsWith("burst-")?1:twoFrames?3:2;}
        private synchronized int burstPoll(StructPollfd[] descriptors){
            now+=mode.equals("burst-budget")?14:1;pollTurns++;
            maxWritesPerTurn=Math.max(maxWritesPerTurn,writesSincePoll);writesSincePoll=0;
            if(awaitingPoll){awaitingPoll=false;eagainPolls++;}
            StructPollfd p=descriptors[0];
            p.revents=(short)(((p.events&OsConstants.POLLIN)!=0&&(!incoming.isEmpty()||eof)?OsConstants.POLLIN:0)
                |((p.events&OsConstants.POLLOUT)!=0?OsConstants.POLLOUT:0));
            return p.revents==0?0:1;
        }
        private synchronized int rawWrite(byte[] bytes,int offset,int count)throws ErrnoException{
            writeAttempts++;writesSincePoll++;if(fdClosed||failWrites)throw new ErrnoException("write",32);
            if(awaitingPoll){hotSpin=true;throw new ErrnoException("fixed-eagain-retry-before-poll",5);}
            if(rawPacketEnd<0){
                check(offset==0&&count>=12,"burst fixture lost actual packet prefix");
                rawPacketEnd=outgoing.size()+ByteBuffer.wrap(bytes,offset,4).getInt()+4;
                rawFramePacket=(bytes[offset+9]&255)==4;if(rawFramePacket)rawFrameStarted=now;
            }
            if(mode.equals("burst-eagain")&&rawFramePacket&&count>=65536&&eagainCount==0){
                eagainCount++;awaitingPoll=true;throw new ErrnoException("write",OsConstants.EAGAIN);
            }
            int n=Math.min(count,65536);outgoing.write(bytes,offset,n);
            if(mode.equals("burst-time"))now+=2;
            check(outgoing.size()<=rawPacketEnd,"burst response bytes interleaved");
            if(mode.equals("burst-input")&&rawFramePacket&&!inputQueued&&outgoing.size()-packetStart>=65536){
                inputQueued=true;inputQueuedAt=writeAttempts;
                try{enqueue(command(4,Action.POINTER_MOVE,false,0,LARGE));}
                catch(Exception invalid){throw new ErrnoException("fixed-burst-input",22);}
            }
            if(outgoing.size()==rawPacketEnd){
                byte[] all=outgoing.toByteArray(),complete=Arrays.copyOfRange(all,packetStart,all.length);
                packetStart=all.length;boolean frame=rawFramePacket;rawPacketEnd=-1;rawFramePacket=false;
                try {Message row=new Reader(new ByteArrayInputStream(complete)).readResponse();
                    messages.add(row);completeBytes.add(complete);transportTypes.add(complete[9]&255);completed(row);}
                catch(Exception invalid){throw new ErrnoException("fixed-fixture-decode",22);}
                if(frame){rawFrameElapsed=(int)(now-rawFrameStarted);
                    if(mode.equals("burst-final")){identityFault=true;birth++;now+=9;}}
            }
            notifyAll();return n;
        }
'''


BURST_CASES = '''
    static void burst(String mode)throws Exception{
        try(Trial t=new Trial(mode)){t.finished();
            check(t.env.keyDown==1&&t.env.keyUp==1,"burst lost held input retirement");
            check(t.shell.cleanup()&&!t.shell.quarantined()&&t.env.fdClosed,"burst lost owned cleanup");
            if(mode.equals("burst-final")){
                check(t.env.identityFault&&t.env.frames==1&&!t.env.has(Type.CLOSED)&&t.shell.sentFrame()==null,
                    "burst final full identity boundary admitted invalid frame reservation");return;
            }
            check(t.env.frames==1&&t.env.has(Type.CLOSED),"writable 15.99MB RAW burst exhausted existing send budget");
            check(t.env.rawFrameElapsed<3000,"burst completed outside existing packet budget");
            int i=t.env.frameIndex(1);Message original=t.env.offeredFrames.get(1L);
            check(i>=0&&t.env.transportTypes.get(i)==4&&original!=null&&original.type==Type.FRAME,"burst silently used another transport");
            check(original.pixels.length==2512*1592*4&&Arrays.equals(t.env.completeBytes.get(i),response(original)),"burst changed exact raw wire bytes");
            check(t.env.maxWritesPerTurn<=4,"writable burst starved the next client read");
            if(mode.equals("burst-input")){
                check(t.env.inputQueued&&t.env.midInputApplied&&t.env.midInputBeforeFrame&&t.env.otherInputs==1,
                    "queued input waited for entire raw frame");
                check(t.env.writesUntilInput<=4,"midpacket input waited more than bounded writable burst");
                check(i<t.env.index(Type.ACK,4),"midpacket input ACK interleaved with frame");
            }else if(mode.equals("burst-eagain"))
                check(t.env.eagainCount==1&&t.env.eagainPolls==1&&!t.env.hotSpin,"EAGAIN was retried before polling");
            else if(mode.equals("burst-time"))
                check(t.env.maxWritesPerTurn<=1,"burst ignored its two millisecond turn budget");
        }
    }
'''


class WriteBurstTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temporary = tempfile.TemporaryDirectory(); cls.addClassCleanup(cls.temporary.cleanup)
        cls.directory = Path(cls.temporary.name)
        pinned(ROOT / 'tests/test_inside_raw_delivery.py', BASE_RAW_SHA)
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
  AndroidInsideWriteBurstTests.Env.current.offered(result);return result;}
}''')
        source = pinned(ROOT / 'tests/java/AndroidInsideFramePacingTests.java', BASE_JAVA_SHA)
        source = once(source, '    static final TaskLease LEASE=', '    static final Geometry LARGE=new Geometry(1,2512,1592,320);\n    static final TaskLease LEASE=')
        source = once(source, '        final String mode;', BURST_ENV + '\n        final String mode;')
        signature = '        public synchronized int write(byte[] bytes,int offset,int count)throws ErrnoException{\n'
        source = once(source, signature, signature + '            if(mode.startsWith("burst-"))return rawWrite(bytes,offset,count);\n')
        source = once(source, 'Action.OPEN,false,0,G));', 'Action.OPEN,false,0,initialGeometry()));')
        source = once(source, 'enqueue(command(2,Action.FOCUS,true,0,G));', 'enqueue(command(2,Action.FOCUS,true,0,initialGeometry()));')
        source = once(source, '                if(frames==2&&', '                if(mode.startsWith("burst-")&&!mode.equals("burst-input"))enqueue(command(4,Action.KEY,false,30,LARGE));\n                else if(frames==2&&')
        source = once(source, '                if(message.requestSequence==2&&', '                if(message.requestSequence==2&&mode.startsWith("burst-"))enqueue(command(3,Action.KEY,true,30,LARGE));\n                else if(message.requestSequence==4&&mode.startsWith("burst-"))enqueue(command(5,mode.equals("burst-input")?Action.KEY:Action.CLOSE,false,mode.equals("burst-input")?30:0,LARGE));\n                else if(message.requestSequence==5&&mode.equals("burst-input"))enqueue(command(6,Action.CLOSE,false,0,LARGE));\n                else if(message.requestSequence==2&&')
        source = once(source, '        public synchronized int poll(StructPollfd[] descriptors,int timeout)throws ErrnoException{',
                      '        public synchronized int poll(StructPollfd[] descriptors,int timeout)throws ErrnoException{\n            if(mode.startsWith("burst-"))return burstPoll(descriptors);')
        source = once(source, '            if(up){upAttempts++;',
                      '            if(this.mode.equals("burst-input")&&event instanceof MotionEvent&&((MotionEvent)event).action==MotionEvent.ACTION_HOVER_MOVE){midInputApplied=true;writesUntilInput=writeAttempts-inputQueuedAt;midInputBeforeFrame=frames==0&&rawFramePacket;}\n            if(up){upAttempts++;')
        source = once(source, '    public static void main(String[] args)', BURST_CASES + '\n    public static void main(String[] args)')
        source = once(source, '        switch(args[0]){', '        switch(args[0]){\n            case "burst-budget":case "burst-input":case "burst-eagain":case "burst-time":case "burst-final":burst(args[0]);break;')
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

    def test_writable_raw_burst_keeps_existing_budget_and_exact_bytes(self): self.exercise('burst-budget')
    def test_midpacket_input_is_applied_within_four_write_attempts(self): self.exercise('burst-input')
    def test_eagain_yields_to_poll_before_another_attempt(self): self.exercise('burst-eagain')
    def test_elapsed_turn_budget_returns_to_client_read(self): self.exercise('burst-time')
    def test_final_byte_birth_fault_never_commits_frame(self): self.exercise('burst-final')


if __name__ == '__main__': unittest.main()
