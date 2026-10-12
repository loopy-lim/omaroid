"""Continuous PCM must never reacquire focus taken by another Android app."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
ROOT=Path(__file__).resolve().parents[1]
JDK=Path(os.environ.get('JAVA_HOME','/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
class PlaybackFocusTests(unittest.TestCase):
    def test_loss_waits_for_gain_or_a_new_stream(self):
        source=ROOT/'android/src/dev/loopy/desktop/PlaybackFocus.java'
        self.assertTrue(source.is_file(),'Continuous Linux PCM can steal Android audio focus back')
        body='''package dev.loopy.desktop; public class FocusCase {
 static void check(boolean value){if(!value)throw new AssertionError("audio focus ownership");}
 public static void main(String[] args){PlaybackFocus f=new PlaybackFocus();
 check(f.mayRequest());f.requested(true);check(f.mayPlay()&&!f.mayRequest());
 f.lost(false);check(!f.mayPlay()&&!f.mayRequest()&&f.waitingForGain());
 f.gained(false);check(f.mayPlay()&&f.volume()==1f);
 f.gained(true);check(f.mayPlay()&&f.volume()==.2f);
 f.lost(true);check(!f.mayPlay()&&!f.mayRequest()&&!f.waitingForGain());
 for(int i=0;i<100;i++)check(!f.mayRequest());
 f.idle();check(!f.mayRequest());f.gained(false);check(!f.mayPlay());f.userResume();check(f.mayRequest());f.requested(false);check(!f.mayPlay()&&!f.mayRequest());
 f.idle();check(f.mayRequest());}}
'''
        with tempfile.TemporaryDirectory() as tmp:
            test=Path(tmp)/'FocusCase.java';test.write_text(body)
            result=subprocess.run([str(JDK/'bin/javac'),'-d',tmp,str(source),str(test)],capture_output=True,text=True,timeout=20)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            result=subprocess.run([str(JDK/'bin/java'),'-cp',tmp,'dev.loopy.desktop.FocusCase'],capture_output=True,text=True,timeout=10)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
