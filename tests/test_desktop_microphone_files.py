"""Native typed publishing preserves private ownership and does not write recordings."""
import json
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT/'android/src/dev/loopy/desktop/DesktopMicrophoneFiles.java'
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
TOKEN = 'session-current'
A = 'a'*32


@unittest.skipUnless((JDK/'bin/javac').is_file(), 'host JDK required')
class MicrophoneFilesTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not SOURCE.is_file(): return
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-microphone-files-')
        cls.base = Path(cls.temp.name)
        harness = cls.base/'MicrophoneFilesCase.java'
        harness.write_text('''package dev.loopy.desktop;
import java.nio.file.*;
public class MicrophoneFilesCase {
 public static void main(String[] args) throws Exception {
  DesktopMicrophoneFiles files=new DesktopMicrophoneFiles(Path.of(args[0]),args[1]);
  if(args[2].equals("activate")) System.out.println(files.activation(args[3]));
  else files.publish(args[2],args[3]);
 }
}''')
        run = subprocess.run([str(JDK/'bin/javac'),'-d',str(cls.base),str(SOURCE),str(harness)],capture_output=True,text=True)
        if run.returncode: raise AssertionError(run.stdout+run.stderr)

    @classmethod
    def tearDownClass(cls):
        if hasattr(cls,'temp'): cls.temp.cleanup()

    def fixture(self, base):
        directory=base/'audio';directory.mkdir(mode=0o700)
        session=directory/'session';session.write_text(TOKEN+'\n');session.chmod(0o600)
        return directory

    def call(self,directory,action,activation=A,token=TOKEN):
        self.assertTrue(SOURCE.is_file(),'No private native microphone publisher')
        return subprocess.run([str(JDK/'bin/java'),'-cp',str(self.base),'dev.loopy.desktop.MicrophoneFilesCase',
                               str(directory),token,action,activation],capture_output=True,text=True,timeout=5)

    def test_current_activation_and_atomic_request_have_private_modes(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory=self.fixture(Path(tmp));run=self.call(directory,'activate')
            self.assertEqual(run.returncode,0,run.stderr)
            self.assertEqual(stat.S_IMODE((directory/('mic-'+A)).stat().st_mode),0o700)
            run=self.call(directory,'start');self.assertEqual(run.returncode,0,run.stderr)
            request=directory/'microphone-request.json'
            self.assertEqual(json.loads(request.read_text()),{'action':'start','session':TOKEN,'activation':A})
            self.assertEqual(stat.S_IMODE(request.stat().st_mode),0o600)
            self.assertEqual((directory/'session').read_text(),TOKEN+'\n')
            self.assertEqual(sorted(p.name for p in directory.iterdir()),['mic-'+A,'microphone-request.json','session'])

    def test_stale_session_cannot_create_activation_or_request(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory=self.fixture(Path(tmp))
            for action in ('activate','start','stop'):
                self.assertNotEqual(self.call(directory,action,token='old-session').returncode,0)
            self.assertEqual([p.name for p in directory.iterdir()],['session'])

    def test_redirected_session_or_request_preserves_outside_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            base=Path(tmp);directory=self.fixture(base);outside=base/'keep';outside.write_text(TOKEN+'\n');outside.chmod(0o600)
            session=directory/'session';session.unlink();session.symlink_to(outside)
            self.assertNotEqual(self.call(directory,'activate').returncode,0)
            session.unlink();session.write_text(TOKEN+'\n');session.chmod(0o600)
            self.assertEqual(self.call(directory,'activate').returncode,0)
            (directory/'microphone-request.json').symlink_to(outside)
            self.assertNotEqual(self.call(directory,'start').returncode,0)
            self.assertEqual(outside.read_text(),TOKEN+'\n')

    def test_untyped_or_escaping_request_cannot_publish(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory=self.fixture(Path(tmp))
            for action,activation in [('exec',A),('start','../outside'),('stop',''),('activate','x'*32)]:
                self.assertNotEqual(self.call(directory,action,activation).returncode,0)
            self.assertEqual([p.name for p in directory.iterdir()],['session'])


if __name__=='__main__':unittest.main()
