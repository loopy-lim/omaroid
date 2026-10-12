"""Execute the real InputConnection against editable/Surface platform boundaries."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get("JAVA_HOME", "/Applications/Android Studio.app/Contents/jbr/Contents/Home"))
STUBS = {
    "android/text/Editable.java": """package android.text;
public interface Editable extends CharSequence {void clear();void replace(String text);} """,
    "android/text/SpannableStringBuilder.java": """package android.text;
public final class SpannableStringBuilder implements Editable {
private String value=""; public void clear(){value="";} public void replace(String s){value=s;}
public int length(){return value.length();}public char charAt(int i){return value.charAt(i);}
public CharSequence subSequence(int a,int b){return value.substring(a,b);}public String toString(){return value;}}""",
    "android/view/inputmethod/BaseInputConnection.java": """package android.view.inputmethod;
import android.text.Editable;import android.view.KeyEvent;
public class BaseInputConnection {public BaseInputConnection(Object view,boolean full){}
public Editable getEditable(){return null;}
public boolean setComposingText(CharSequence text,int cursor){getEditable().replace(text.toString());return true;}
public boolean commitText(CharSequence text,int cursor){return true;}
public boolean finishComposingText(){return true;}
public boolean deleteSurroundingText(int before,int after){return true;}
public boolean deleteSurroundingTextInCodePoints(int before,int after){return true;}
public boolean sendKeyEvent(KeyEvent event){return false;}public void closeConnection(){}}""",
    "dev/loopy/desktop/DesktopSurface.java": """package dev.loopy.desktop;
import java.util.*;import android.view.KeyEvent;
final class DesktopSurface {final List<String> sent=new ArrayList<>();boolean accept=true;
boolean commitText(String text){if(!accept)return false;sent.add("text:"+text);return true;}
boolean imeEvent(KeyEvent event){sent.add("key:"+event.getAction()+":"+event.getKeyCode());return true;}
boolean imeKey(int code){sent.add("delete:"+code);return true;}}""",
}
HARNESS = """package dev.loopy.desktop;
import android.view.KeyEvent;import java.util.*;
public final class ConnectionHarness {
static void check(boolean v,String reason){if(!v)throw new AssertionError(reason);}
public static void main(String[] args){DesktopSurface surface=new DesktopSurface();DesktopInputConnection c=new DesktopInputConnection(surface);
c.setComposingText("한글😀",1);String mode=args[0];
if(mode.equals("enter")){
check(c.sendKeyEvent(new KeyEvent(1,1,0,66,0,0,-1,0,0,257)),"composition ENTER refused");
check(c.sendKeyEvent(new KeyEvent(1,1,1,66,0,0,-1,0,0,257)),"composition ENTER UP refused");
check(surface.sent.equals(Arrays.asList("text:한글😀","key:0:66","key:1:66")),"ENTER overtook preedit: "+surface.sent);
check(c.getEditable().length()==0,"accepted composition was retained");
c.finishComposingText();check(surface.sent.size()==3,"composition was committed twice");}
else if(mode.equals("reject-enter")){surface.accept=false;
check(!c.sendKeyEvent(new KeyEvent(1,1,0,66,0,0,-1,0,0,257)),"failed composition still executed ENTER");
check(surface.sent.isEmpty(),"rejected preedit leaked key: "+surface.sent);
check(c.getEditable().toString().equals("한글😀"),"rejection lost preedit");}
else if(mode.equals("reject-text")){surface.accept=false;
check(!c.commitText("한글😀",1),"rejected commit accepted");
check(!c.finishComposingText(),"rejected finish accepted");
check(c.getEditable().toString().equals("한글😀"),"rejected commit erased composition");}
else if(mode.equals("closed")){c.cancel();check(!c.commitText("lost",1),"closed connection committed");
check(!c.sendKeyEvent(new KeyEvent(1,1,0,66,0,0,-1,0,0,257)),"closed connection leaked key");check(surface.sent.isEmpty(),"closed connection emitted input");}
}}
"""


@unittest.skipUnless((JDK / "bin/javac").is_file(), "host JDK required")
class DesktopInputConnectionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix="loopy-ime-connection-")
        cls.addClassCleanup(cls.tmp.cleanup)
        folder = Path(cls.tmp.name)
        sources = []
        for name, text in STUBS.items():
            path = folder / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
            sources.append(path)
        harness = folder / "ConnectionHarness.java"
        harness.write_text(HARNESS)
        sources += [harness, ROOT / "android/src/dev/loopy/desktop/DesktopInputConnection.java",
                    ROOT / "tests/java/terminal-fixtures/android/view/KeyEvent.java",
                    ROOT / "tests/java/input-fixtures/android/view/InputDevice.java"]
        result = subprocess.run([str(JDK / "bin/javac"), "-encoding", "UTF-8", "-d", str(folder), *map(str, sources)],
                                capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def execute(self, name):
        result = subprocess.run([str(JDK / "bin/java"), "-cp", self.tmp.name,
                                 "dev.loopy.desktop.ConnectionHarness", name], capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_enter_finishes_composition_before_guest_key(self):
        self.execute("enter")

    def test_rejected_composition_never_executes_enter(self):
        self.execute("reject-enter")

    def test_rejected_commit_keeps_preedit_for_retry(self):
        self.execute("reject-text")

    def test_closed_connection_cannot_emit_text_or_keys(self):
        self.execute("closed")


if __name__ == "__main__":
    unittest.main()
