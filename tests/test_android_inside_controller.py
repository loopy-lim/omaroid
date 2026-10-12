"""Run the exact pure policy block; compiler execution belongs to the root agent."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT=Path(__file__).resolve().parents[1]
JDK=Path(os.environ.get('JAVA_HOME','/Applications/Android Studio.app/Contents/jbr/Contents/Home'))

class InsideHostControllerTests(unittest.TestCase):
    def test_service_owned_permission_identity_and_cleanup_lifecycle(self):
        source=(ROOT/'android/src/dev/loopy/desktop/AndroidInsideHostController.java').read_text()
        policy=source.split('// BEGIN PURE POLICY\n',1)[1].split('// END PURE POLICY',1)[0]
        with tempfile.TemporaryDirectory() as tmp:
            target=Path(tmp)/'AndroidInsideHostController.java'
            target.write_text('package dev.loopy.desktop; public final class AndroidInsideHostController {\n'+policy+'}\n')
            compiled=subprocess.run([str(JDK/'bin/javac'),'-d',tmp,str(target),str(ROOT/'tests/java/AndroidInsideHostControllerTests.java')],capture_output=True,text=True,timeout=30)
            self.assertEqual(compiled.returncode,0,compiled.stdout+compiled.stderr)
            result=subprocess.run([str(JDK/'bin/java'),'-cp',tmp,'dev.loopy.desktop.AndroidInsideHostControllerTests'],capture_output=True,text=True,timeout=15)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
