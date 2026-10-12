"""Actual Activity error methods with only Android UI effects substituted.

This verifies error routing, not a full Activity lifecycle or physical screen.
"""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', str(Path.home() / '.sdkman/candidates/java/17.0.10-tem')))


def method(text, signature):
    start = text.index(signature)
    brace = text.index('{', start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (text[end] == '{') - (text[end] == '}')
        end += 1
    return text[start:end]


class OperationErrorUiTests(unittest.TestCase):
    def test_failed_shortcut_preserves_desktop_but_fatal_error_exposes_recovery(self):
        source = (ROOT / 'android/src/dev/loopy/desktop/MainActivity.java').read_text()
        methods = '\n'.join(method(source, s) for s in (
            'public void showOperationError(', 'public void showError(', 'private void showFocusError('))
        stub = '''package android.widget;
public final class Toast {
 public static final int LENGTH_LONG=1; public static int shown;
 public static Toast makeText(Object context,CharSequence text,int duration){return new Toast();}
 public void show(){shown++;}
}'''
        harness = '''package dev.loopy.desktop;
public final class ErrorUiHarness {
 static final class Chrome {boolean full=true;boolean fullscreen(){return full;}}
 static final class Status {String text;void setText(String v){text=v;}}
 static final class Focus {int releases;void release(){releases++;}}
 final Chrome chrome=new Chrome(); final Status status=new Status(); final Focus linuxFocus=new Focus();
 int controlsOpened; boolean inputSuspended;
 void openControls(){controlsOpened++;inputSuspended=true;chrome.full=false;}
 %s
 public static void main(String[] args){
  ErrorUiHarness desktop=new ErrorUiHarness();desktop.showOperationError("shortcut failed");
  if(!desktop.chrome.full || desktop.controlsOpened!=0 || desktop.inputSuspended || desktop.linuxFocus.releases!=0)
    throw new AssertionError("failed editing command escaped desktop/input ownership");
  if(!"shortcut failed".equals(desktop.status.text) || android.widget.Toast.shown!=1)
    throw new AssertionError("fullscreen failure was hidden");
  ErrorUiHarness controls=new ErrorUiHarness();controls.chrome.full=false;controls.showOperationError("launch failed");
  if(controls.controlsOpened!=0 || controls.chrome.full || !"launch failed".equals(controls.status.text))
    throw new AssertionError("existing controls changed mode instead of displaying error");
  if(android.widget.Toast.shown!=1)throw new AssertionError("visible controls received duplicate notification");
  ErrorUiHarness fatal=new ErrorUiHarness();fatal.showError("display lost");
  if(fatal.chrome.full || fatal.controlsOpened!=1 || fatal.linuxFocus.releases!=1 || !fatal.inputSuspended)
    throw new AssertionError("fatal display failure did not expose recovery");
  System.out.println("PASS real error methods: operation retains desktop, fatal exposes recovery");
 }
}''' % methods
        with tempfile.TemporaryDirectory(prefix='loopy-error-ui-', dir='/tmp') as directory:
            out = Path(directory)
            toast = out / 'android/widget/Toast.java'; toast.parent.mkdir(parents=True); toast.write_text(stub)
            main = out / 'ErrorUiHarness.java'; main.write_text(harness)
            built = subprocess.run([str(JDK / 'bin/javac'), '-d', directory, str(toast), str(main)], capture_output=True, text=True)
            self.assertEqual(built.returncode, 0, built.stderr)
            run = subprocess.run([str(JDK / 'bin/java'), '-cp', directory, 'dev.loopy.desktop.ErrorUiHarness'], capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stderr)


if __name__ == '__main__': unittest.main()
