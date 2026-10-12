"""The stream assembler must preserve stereo frames across arbitrary FIFO read boundaries."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))

class PcmFramesTests(unittest.TestCase):
    def test_split_reads_preserve_samples_and_never_deliver_partial_stereo_frames(self):
        source = ROOT/'android/src/dev/loopy/desktop/PcmFrames.java'
        self.assertTrue(source.is_file(), 'Android has no PCM frame boundary assembler')
        body = '''package dev.loopy.desktop;
import java.io.ByteArrayOutputStream; import java.util.Arrays;
public class PcmCase {
 public static void main(String[] args) throws Exception {
  byte[] expected=new byte[4000];new java.util.Random(17).nextBytes(expected);
  ByteArrayOutputStream output=new ByteArrayOutputStream();
  PcmFrames assembler=new PcmFrames();
  int position=0;
  while(position<expected.length){int size=Math.min(1+position%31,expected.length-position);
   assembler.accept(Arrays.copyOfRange(expected,position,position+size),size,(bytes,count)->{
    if(count%4!=0)throw new AssertionError("partial stereo frame");output.write(bytes,0,count);});position+=size;}
  if(!Arrays.equals(expected,output.toByteArray()))throw new AssertionError("samples dropped or reordered");
  if(PcmFrames.nonzero(new byte[32],32))throw new AssertionError("silence requests audio focus");
  if(!PcmFrames.nonzero(new byte[]{0,0,0,1},4))throw new AssertionError("audible sample ignored");
 }
}'''
        with tempfile.TemporaryDirectory() as tmp:
            file=Path(tmp)/'PcmCase.java';file.write_text(body)
            compiled=subprocess.run([str(JDK/'bin/javac'),'-d',tmp,str(source),str(file)],capture_output=True,text=True,timeout=20)
            self.assertEqual(compiled.returncode,0,compiled.stdout+compiled.stderr)
            run=subprocess.run([str(JDK/'bin/java'),'-cp',tmp,'dev.loopy.desktop.PcmCase'],capture_output=True,text=True,timeout=10)
            self.assertEqual(run.returncode,0,run.stdout+run.stderr)
