"""A stale, foreign or truncated companion result must not open a new desktop."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
JDK = Path(os.environ.get('JAVA_HOME', '/Applications/Android Studio.app/Contents/jbr/Contents/Home'))
HARNESS = r'''
package dev.loopy.desktop;
import java.util.*;
public class NativeTermuxProtocolTest {
  static final String ID="01234567-89ab-4cde-8123-0123456789ab";
  static void check(boolean b,String why) {if(!b)throw new AssertionError(why);}
  static Map<String,Object> report(String action,String status) {
    Map<String,Object> m=new HashMap<>();m.put("schema",1);m.put("action",action);
    m.put("request",ID);m.put("uid",10200);m.put("status",status);
    m.put("display",":20");m.put("xReady",true);m.put("wmReady",true);return m;
  }
  static NativeTermuxProtocol.Outcome accept(NativeTermuxProtocol.Request r,Map<String,Object> m) {
    return NativeTermuxProtocol.accept(r,ID,-1,0,2,"{}",m,1200);
  }
  public static void main(String[] args) {
    NativeTermuxProtocol.Request r=new NativeTermuxProtocol.Request("start",ID,10200,1000);
    if(args[0].equals("command")) {
      check(Arrays.equals(r.arguments(),new String[]{"/data/data/com.termux/files/home/.local/share/loopy-native/runtime.py","start",ID}),"fixed argv");
      try {new NativeTermuxProtocol.Request("start; rm -rf",ID,10200,1000);throw new AssertionError("unknown action accepted");}catch(IllegalArgumentException ok){}
      try {new NativeTermuxProtocol.Request("start","../../x",10200,1000);throw new AssertionError("invalid identity accepted");}catch(IllegalArgumentException ok){}
    } else if(args[0].equals("ready")) {
      NativeTermuxProtocol.Outcome o=accept(r,report("start","ready"));
      check(o.ok&&o.status.equals("ready")&&o.display.equals(":20"),"real ready report accepted");
      Map<String,Object> m=report("start","ready");m.put("wmReady",false);check(!accept(r,m).ok,"X transport alone is not a desktop");
      m=report("start","ready");m.put("display",":0;other");check(!accept(r,m).ok,"foreign display rejected");
    } else if(args[0].equals("identity")) {
      for(String k:new String[]{"uid","request","action","schema"}) {
        Map<String,Object> m=report("start","ready");m.put(k,k.equals("uid")?10201:k.equals("schema")?true:"foreign");
        check(!accept(r,m).ok,"identity field "+k+" rejected");
      }
      check(!NativeTermuxProtocol.accept(r,"foreign",-1,0,2,"{}",report("start","ready"),1200).ok,"callback id mismatch");
      check(!NativeTermuxProtocol.accept(r,ID,-1,0,2,"{}",report("start","ready"),92000).ok,"expired callback");
      check(!NativeTermuxProtocol.accept(r,ID,-1,0,2,"{}",report("start","ready"),999).ok,"backwards clock");
    } else if(args[0].equals("transport")) {
      Map<String,Object> m=report("start","ready");
      check(!NativeTermuxProtocol.accept(r,ID,2,0,2,"{}",m,1200).ok,"internal error overrides exit0");
      check(!NativeTermuxProtocol.accept(r,ID,-1,9,2,"{}",m,1200).ok,"nonzero exit overrides ready");
      check(!NativeTermuxProtocol.accept(r,ID,-1,0,999,"{}",m,1200).ok,"truncated result");
      char[] bytes=new char[16385];Arrays.fill(bytes,'a');String huge=new String(bytes);
      check(!NativeTermuxProtocol.accept(r,ID,-1,0,huge.length(),huge,m,1200).ok,"oversize result");
    } else if(args[0].equals("actions")) {
      for(String[] pair:new String[][]{{"stop","stopped"},{"doctor","stopped"},{"input","applied"},{"restore","restored"}}) {
        NativeTermuxProtocol.Request q=new NativeTermuxProtocol.Request(pair[0],ID,10200,1000);
        check(accept(q,report(pair[0],pair[1])).ok,"expected action result "+pair[0]);
        check(!accept(q,report(pair[0],"unexpected")).ok,"unsupported status");
      }
      Map<String,Object> m=report("start","failed");m.put("reason","display probe failed");
      check(!accept(r,m).ok&&accept(r,m).message.contains("display probe failed"),"visible helper failure");
    } else throw new AssertionError("unknown case");
  }
}
'''


@unittest.skipUnless((JDK / 'bin/javac').is_file(), 'host JDK required')
class NativeTermuxProtocolTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='loopy-termux-protocol-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.output = Path(cls.temp.name)
        harness = cls.output / 'NativeTermuxProtocolTest.java'
        harness.write_text(HARNESS)
        source = ROOT / 'android/src/dev/loopy/desktop/NativeTermuxProtocol.java'
        cls.source = source
        if not source.is_file(): return
        result = subprocess.run([str(JDK / 'bin/javac'), '-d', str(cls.output), str(source), str(harness)],
                                capture_output=True, text=True, timeout=20)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        self.assertTrue(self.source.is_file(), 'native companion result validation is not implemented')
        result = subprocess.run([str(JDK / 'bin/java'), '-cp', str(self.output),
                                 'dev.loopy.desktop.NativeTermuxProtocolTest', case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_only_fixed_command_and_valid_request_identity(self): self.run_case('command')
    def test_display_and_window_manager_are_required(self): self.run_case('ready')
    def test_stale_or_foreign_identity_cannot_promote_current_request(self): self.run_case('identity')
    def test_transport_failure_and_truncation_cannot_promote_ready(self): self.run_case('transport')
    def test_action_result_and_failure_are_explicit(self): self.run_case('actions')
