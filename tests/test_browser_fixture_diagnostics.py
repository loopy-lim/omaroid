"""Execute the actual generated fixture server and passive DOM JavaScript."""
import ast
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
FIXTURE = ROOT / "android/test/dev/loopy/desktop/BrowserFixture.java"


def scripts():
    source = FIXTURE.read_text()
    body = source.split('private static final String SCRIPT = String.join("\\n",', 1)[1].split(') + "\\n";', 1)[0]
    server = "\n".join(json.loads(line.strip().removesuffix(',')) for line in body.splitlines() if line.strip()) + "\n"
    tree = ast.parse(server)
    page = next(node.value.value for node in tree.body if isinstance(node, ast.Assign)
                and any(isinstance(target, ast.Name) and target.id == "page" for target in node.targets))
    return server, re.search(r"<script>(.*?)</script>", page.decode(), re.S).group(1)


HARNESS = r'''
const assert = require('node:assert/strict'), fs = require('node:fs'), vm = require('node:vm');
const source = fs.readFileSync(process.argv[2], 'utf8');
const flush = async () => { for (let i=0; i<20; i++) await Promise.resolve(); };
function browser({gatedInput=false, gatedDiagnostic=false, failDiagnostic=false}={}) {
  let now=0, next=1, focused=true;
  let diagnosticActive=0,maxDiagnosticActive=0;
  const timers=new Map(), listeners=new Map(), windowListeners=new Map(), requests=[], pendingInput=[], pendingDiagnostic=[],diagnosticTimes=[],controllers=[];
  class FakeAbortController {
    constructor(){this.signal={aborted:false,listeners:[],addEventListener(type,callback){if(type==='abort')this.listeners.push(callback);}};controllers.push(this);}
    abort(){if(this.signal.aborted)return;this.signal.aborted=true;for(const callback of this.signal.listeners)callback();}
  }
  const field={id:'code', value:'', selectionStart:0, selectionEnd:0,
    focus() { document.activeElement=field; }, getBoundingClientRect:()=>({x:1,y:2,width:3,height:4}),
    addEventListener(type, callback) { if(!listeners.has(type)) listeners.set(type,[]); listeners.get(type).push(callback); }};
  const form={}, button={id:'click'}, document={querySelector:name=>({'#code':field,'#form':form,'#click':button})[name],
    hasFocus:()=>focused, activeElement:field, body:{style:{}}};
  const context={document, innerWidth:800, innerHeight:600, scrollY:0, encodeURIComponent,AbortController:FakeAbortController,
    requestAnimationFrame:callback=>callback(),
    addEventListener(type,callback) { if(!windowListeners.has(type)) windowListeners.set(type,[]); windowListeners.get(type).push(callback); },
    setTimeout(callback,delay) { const id=next++; timers.set(id,{at:now+delay,callback}); return id; },
    clearTimeout:id=>timers.delete(id),
    fetch(url,options={}) {
      requests.push(url);
      if(gatedInput&&url.startsWith('/input?')) return new Promise(resolve=>pendingInput.push(resolve));
      if(url.startsWith('/ime-diag?')) {
        diagnosticTimes.push(now);
        if(failDiagnostic) return Promise.reject(new Error('diagnostic unavailable'));
        if(gatedDiagnostic) return new Promise((resolve,reject)=>{
          let settled=false;diagnosticActive++;maxDiagnosticActive=Math.max(maxDiagnosticActive,diagnosticActive);
          pendingDiagnostic.push(value=>{if(!settled){settled=true;diagnosticActive--;resolve(value);}});
          if(options.signal)options.signal.addEventListener('abort',()=>{if(!settled){settled=true;diagnosticActive--;reject(new Error('aborted'));}});
        });
      }
      return Promise.resolve({ok:true});
    }};
  vm.runInNewContext(source,context);
  const urls=prefix=>requests.filter(url=>url.startsWith(prefix));
  return {field,form,document,button,pendingInput,pendingDiagnostic,controllers,diagnosticTimes,
    activeDiagnostics:()=>diagnosticActive,maxActiveDiagnostics:()=>maxDiagnosticActive,
    event(type,details={}) { const event={key:'',code:'',isComposing:false,inputType:'',...details};
      for(const listener of listeners.get(type)||[]) listener(event);
      if(field['on'+type]) field['on'+type](event); },
    input(value) { field.value=value; field.selectionStart=field.selectionEnd=value.length; this.event('input',{inputType:'insertText'}); },
    focus(value) { focused=value; document.activeElement=value?field:button;
      for(const listener of windowListeners.get(value?'focus':'blur')||[]) listener(); },
    submit() { let prevented=false; form.onsubmit({preventDefault(){prevented=true;}}); assert.equal(prevented,true); },
    advance(delta) { const end=now+delta; for(;;) { const first=[...timers.entries()].sort((a,b)=>a[1].at-b[1].at)[0];
      if(!first||first[1].at>end) break; now=first[1].at; timers.delete(first[0]); first[1].callback(); } now=end; },
    diagnostics:()=>urls('/ime-diag?').map(url=>JSON.parse(decodeURIComponent(url.split('=')[1]))),
    inputs:()=>urls('/input?'), submits:()=>urls('/submit?')};
}
const cases=[
  ['1400 Unicode events produce bounded coalesced snapshots with exact final DOM metadata',async()=>{
    const b=browser(); b.event('compositionstart');
    for(let i=1;i<=1400;i++) { b.event('keydown',{key:'가',code:'KeyA'}); b.event('beforeinput',{inputType:'insertText'});
      b.input('가'.repeat(i)); b.event('keyup',{key:'가',code:'KeyA'}); b.advance(1); }
    b.input('가'.repeat(1400)+'😀'); b.event('compositionend'); await flush();
    assert.ok(b.diagnostics().length>=1&&b.diagnostics().length<=7,'diagnostic never refreshed or exceeded5Hz');
    b.advance(201); await flush(); const d=b.diagnostics().at(-1);
    assert.ok(b.diagnostics().length<=8); assert.equal(d.value_utf16,1402); assert.equal(d.value_codepoints,1401);
    assert.equal(d.counts.keydown,1400); assert.equal(d.counts.keyup,1400); assert.equal(d.counts.input,1401);
    assert.equal(d.counts.beforeinput,1400); assert.equal(d.counts.compositionstart,1); assert.equal(d.counts.compositionend,1);
    assert.equal(d.document_focus,true); assert.equal(d.active_element_id,'code'); assert.equal(d.active_is_field,true);
    assert.equal(d.selection_start,1402); assert.equal(d.selection_end,1402); assert.equal('value' in d,false);
    assert.equal(b.inputs().length,1); assert.equal(decodeURIComponent(b.inputs()[0].split('=')[1]),'가'.repeat(1400)+'😀');
  }],
  ['blocked diagnostics cannot bypass or block the serialized exact input-submit barrier',async()=>{
    const b=browser({gatedInput:true,gatedDiagnostic:true}); b.input('old'); b.advance(201); await flush();
    assert.equal(b.diagnostics().length,1); b.field.value='조합😀'; b.event('keydown',{key:'Enter',code:'Enter'});
    b.event('keyup',{key:'Enter',code:'Enter'}); b.submit(); await flush();
    assert.deepEqual(b.inputs(),['/input?value=old']); assert.equal(b.submits().length,0);
    b.pendingInput.shift()({ok:true}); await flush(); assert.equal(b.inputs().length,2); assert.equal(b.submits().length,0);
    b.pendingInput.shift()({ok:true}); await flush();
    assert.deepEqual(b.submits(),['/submit?value=%EC%A1%B0%ED%95%A9%F0%9F%98%80']);
    b.advance(201); await flush(); assert.equal(b.diagnostics().length,1,'in-flight diagnostic requests accumulated');
    b.pendingDiagnostic.shift()({ok:true}); await flush(); b.advance(201); await flush();
    const d=b.diagnostics().at(-1); assert.equal(b.diagnostics().length,2); assert.equal(d.counts.enter_down,1);
    assert.equal(d.counts.enter_up,1); assert.equal(d.last_key,'Enter'); assert.equal(d.last_code,'Enter'); assert.equal(d.value_codepoints,3);
  }],
  ['focus selection and composition metadata are sampled from the live DOM',async()=>{
    const b=browser(); b.input('한글😀'); b.field.selectionStart=1; b.field.selectionEnd=4;
    b.focus(false); b.event('beforeinput',{inputType:'insertCompositionText',isComposing:true}); b.advance(201); await flush();
    const d=b.diagnostics().at(-1); assert.equal(d.document_focus,false); assert.equal(d.active_element_id,'click');
    assert.equal(d.active_is_field,false); assert.equal(d.selection_start,1); assert.equal(d.selection_end,4);
    assert.equal(d.last_input_type,'insertCompositionText'); assert.equal(d.last_is_composing,true);
  }],
  ['diagnostic fetch failure leaves exact form submit usable and can be retried',async()=>{
    const b=browser({failDiagnostic:true}); b.input('first'); b.advance(201); await flush();
    b.input('later😀'); b.advance(201); await flush(); assert.equal(b.diagnostics().length,2);
    b.submit(); await flush(); assert.deepEqual(b.submits(),['/submit?value=later%F0%9F%98%80']);
  }],
  ['continuous non-inserting keys cannot starve fresh DOM and event counters',async()=>{
    const b=browser();b.advance(201);await flush();b.input('가'.repeat(318));
    for(let i=0;i<20;i++){b.event('keydown',{key:'Escape',code:'Escape'});b.event('keyup',{key:'Escape',code:'Escape'});b.advance(40);await flush();}
    assert.equal(b.diagnostics().at(-1).value_codepoints,318);
    assert.ok(b.diagnostics().at(-1).counts.keydown>=15,'continuous keys kept the diagnostic at initialcounts0');
    assert.equal(decodeURIComponent(b.inputs().at(-1).split('=')[1]),'가'.repeat(318));
    for(let i=1;i<b.diagnosticTimes.length;i++)assert.ok(b.diagnosticTimes[i]-b.diagnosticTimes[i-1]>=200,'requests exceeded5Hz');
    b.advance(201);await flush();assert.equal(b.diagnostics().at(-1).counts.keydown,20);
    assert.equal(b.diagnostics().at(-1).counts.input,1);
  }],
  ['never-resolving initial diagnostic is aborted and latest dirty state remains independent of submit',async()=>{
    const b=browser({gatedDiagnostic:true});b.advance(201);await flush();
    b.input('latest😀');b.advance(201);await flush();assert.equal(b.diagnostics().length,1);
    b.submit();await flush();assert.deepEqual(b.submits(),['/submit?value=latest%F0%9F%98%80']);
    b.advance(1800);await flush();assert.equal(b.controllers[0].signal.aborted,true,'initialflight survived2sec');
    assert.equal(b.activeDiagnostics(),0);b.advance(201);await flush();
    assert.equal(b.diagnostics().length,2);assert.equal(b.diagnostics().at(-1).value_codepoints,7);
    assert.equal(b.diagnostics().at(-1).counts.input,1);assert.equal(b.diagnostics().at(-1).abort_controller_supported,true);
    assert.equal(b.maxActiveDiagnostics(),1,'abortedflight was replaced before actuallyclosing');
    b.advance(2001);await flush();assert.equal(b.activeDiagnostics(),0,'latestdiagnostic leaked a blockedflight');
  }]
];
(async()=>{let failures=0; for(const [name,test] of cases) {try{await test();console.log('PASS '+name);}
  catch(error){failures++;console.error('FAIL '+name+'\n'+error.stack);}}
  console.log(`${cases.length-failures}/${cases.length} passed`); process.exitCode=failures?1:0;})();
'''


class BrowserFixtureDiagnosticsTests(unittest.TestCase):
    def test_generated_python_server_accepts_owned_diagnostic_endpoint(self):
        server, _ = scripts()
        compile(server, "generated-browser-fixture.py", "exec")
        with tempfile.TemporaryDirectory(prefix="loopy-dom-diagnostic-") as temporary:
            root = Path(temporary)
            source = root / "server.py"; source.write_text(server)
            process = subprocess.Popen([sys.executable, str(source), str(root)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                port = None; until = time.monotonic() + 3
                while time.monotonic() < until:
                    if (root / "port").is_file():
                        value = (root / "port").read_text()
                        if re.fullmatch(r"[0-9]{1,5}", value): port = int(value); break
                    self.assertIsNone(process.poll(), "generated HTTP fixture exited before readiness")
                    time.sleep(.01)
                self.assertIsNotNone(port, "generated HTTP fixture did not become ready")
                payload = json.dumps({"document_focus": True, "value_codepoints": 1401, "counts": {"keydown": 1400}})
                with urllib.request.urlopen(f"http://127.0.0.1:{port}/ime-diag?value=" + urllib.parse.quote(payload), timeout=2) as response:
                    self.assertEqual(response.read(), b"ok")
                self.assertEqual(json.loads((root / "ime-diag").read_text()), json.loads(payload))
            finally:
                process.terminate()
                try: process.wait(timeout=2)
                except subprocess.TimeoutExpired: process.kill(); process.wait(timeout=2)

    @unittest.skipUnless(shutil.which("node"), "host Node required for actual fixture JavaScript")
    def test_actual_fixture_javascript_coalesces_passive_dom_without_changing_submit_order(self):
        _, javascript = scripts()
        with tempfile.TemporaryDirectory(prefix="loopy-dom-javascript-") as temporary:
            root = Path(temporary)
            source = root / "fixture.js"; source.write_text(javascript)
            harness = root / "test.js"; harness.write_text(HARNESS)
            result = subprocess.run([shutil.which("node"), str(harness), str(source)], text=True, capture_output=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn("6/6 passed", result.stdout)


if __name__ == "__main__": unittest.main()
