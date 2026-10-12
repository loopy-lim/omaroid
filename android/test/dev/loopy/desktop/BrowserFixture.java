package dev.loopy.desktop;

import android.content.Context;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONObject;

/** Local deterministic HTTP/JavaScript witness, running as a real Linux process. */
final class BrowserFixture implements AutoCloseable {
    final Path directory;
    final String guestDirectory;
    private final RuntimeSession runtime;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Future<RuntimeResult> process;
    BrowserFixture(Context context) throws Exception {
        String name = "browser-proof-" + UUID.randomUUID();
        directory = SharedFilesProvider.directory(context).toPath().resolve(name);
        Files.createDirectory(directory);
        guestDirectory = "/mnt/shared/" + name;
        Files.write(directory.resolve("server.py"), SCRIPT.getBytes(StandardCharsets.UTF_8));
        runtime = new RuntimeSession(context);
        process = worker.submit(() -> runtime.runPersistent(Arrays.asList("/usr/bin/python3", guestDirectory + "/server.py", guestDirectory)));
    }
    String url() throws Exception {
        long until = SystemClock.elapsedRealtime() + 15000;
        do {
            String value = await("port", null, 15000).trim();
            if (value.matches("[0-9]{1,5}") && Integer.parseInt(value) > 0 && Integer.parseInt(value) <= 65535)
                return "http://127.0.0.1:" + value;
            SystemClock.sleep(20);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Linux HTTP witness did not publish a complete port");
    }
    String await(String name, String expected, long timeout) throws Exception {
        long until = SystemClock.elapsedRealtime() + timeout;
        do {
            Path file = directory.resolve(name);
            if (Files.isRegularFile(file)) {
                String value = TextFiles.readString(file);
                if (expected == null || value.equals(expected)) return value;
            }
            if (process.isDone()) throw new AssertionError("Linux HTTP witness exited: " + process.get().stderr);
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError("Browser did not produce " + name + " witness");
    }
    JSONObject fieldBounds() throws Exception { return new JSONObject(await("field", null, 10000)); }
    /** Snapshot only generated fixture data before close deletes the witness files. */
    JSONObject snapshot(String expected) throws Exception {
        JSONObject result = new JSONObject().put("fixture_directory", directory.getFileName().toString())
            .put("server_process_done", process.isDone());
        if (expected != null) result.put("expected", summary(expected.getBytes(StandardCharsets.UTF_8), expected, 64));
        for (String name : new String[]{"input", "submit", "last_request"}) {
            int limit = name.equals("last_request") ? 16384 : 65536;
            try {
                result.put(name, snapshotFile(directory.resolve(name), name.equals("last_request") ? null : expected,
                    limit, name.equals("last_request") ? 256 : 64));
            } catch (Exception failure) { result.put(name, new JSONObject().put("read_error", failure.getClass().getSimpleName())); }
        }
        try {
            JSONObject sample = snapshotFile(directory.resolve("ime-diag"), null, 4096, 4096);
            result.put("ime_diag", sample);
            if (sample.optBoolean("exists") && !sample.optBoolean("truncated") && !sample.optBoolean("read_refused"))
                result.put("passive_dom", new JSONObject(sample.getString("prefix")));
        } catch (Exception failure) { result.put("ime_diag_error", failure.getClass().getSimpleName()); }
        return result;
    }
    static JSONObject snapshotFile(Path file, String expected, int limit, int snippet) throws Exception {
        JSONObject result = new JSONObject().put("exists", Files.exists(file));
        if (!Files.exists(file)) return result;
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file)) return result.put("read_refused", true);
        long size = Files.size(file);
        byte[] bytes;
        try (java.io.InputStream input = Files.newInputStream(file);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[2048];
            while (output.size() <= limit) {
                int count = input.read(buffer, 0, Math.min(buffer.length, limit + 1 - output.size()));
                if (count < 0) break;
                output.write(buffer, 0, count);
            }
            bytes = output.toByteArray();
        }
        boolean truncated = bytes.length > limit || size > limit;
        if (bytes.length > limit) bytes = Arrays.copyOf(bytes, limit);
        String value = new String(bytes, StandardCharsets.UTF_8);
        result.put("file_bytes_before_read", size).put("sample_bytes", bytes.length).put("truncated", truncated)
            .put("sha256_scope", truncated ? "bounded_prefix" : "sampled_complete_file");
        JSONObject text = summary(bytes, value, snippet);
        for (String key : new String[]{"utf8_bytes", "codepoints", "sha256", "prefix", "suffix"}) result.put(key, text.get(key));
        if (expected != null) result.put("exact_expected", !truncated && expected.equals(value));
        return result;
    }
    private static JSONObject summary(byte[] bytes, String value, int snippet) throws Exception {
        StringBuilder hash = new StringBuilder();
        for (byte part : java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            hash.append(String.format(java.util.Locale.ROOT, "%02x", part & 255));
        int points = value.codePointCount(0, value.length()), count = Math.min(points, snippet);
        return new JSONObject().put("utf8_bytes", bytes.length).put("codepoints", points).put("sha256", hash.toString())
            .put("prefix", value.substring(0, value.offsetByCodePoints(0, count)))
            .put("suffix", value.substring(value.offsetByCodePoints(0, points - count)));
    }
    @Override public void close() {
        runtime.close(); worker.shutdownNow();
        try {
            for (String name : new String[]{"server.py", "port", "ready", "field", "focus", "keys", "input", "submit", "scroll", "click", "last_request", "ime-diag"}) Files.deleteIfExists(directory.resolve(name));
            Files.deleteIfExists(directory);
        } catch (Exception ignored) { }
    }
    private static final String SCRIPT = String.join("\n",
        "import http.server, pathlib, sys, urllib.parse",
        "root = pathlib.Path(sys.argv[1])",
        "page = b'''<!doctype html><meta charset=\"utf-8\"><title>Loopy Browser Ready</title>",
        "<style>body{font:24px sans-serif;padding:40px;background:#f6f4ef;color:#222}",
        "input,button{font:24px sans-serif;padding:12px}section{height:2400px}</style>",
        "<h1>Loopy Linux Browser</h1><p>Real HTTP, JavaScript and keyboard input.</p>",
        "<form id=\"form\"><input id=\"code\" autofocus><button>Save witness</button></form>",
        "<button id=\"click\">Pointer witness</button><section>Scroll this document</section>",
        "<script>const code=document.querySelector('#code');",
        "const counts={keydown:0,keyup:0,enter_down:0,enter_up:0,input:0,beforeinput:0,compositionstart:0,compositionend:0};",
        "let lastKey='',lastCode='',lastComposing=false,lastInputType='',diagTimer=null,diagInFlight=false,diagDirty=false;",
        "const short=(value,limit)=>String(value||'').slice(0,limit);",
        "function scheduleDiagnostic(){diagDirty=true;if(diagTimer===null)diagTimer=setTimeout(publishDiagnostic,200)}",
        "function publishDiagnostic(){diagTimer=null;if(diagInFlight||!diagDirty)return;diagDirty=false;diagInFlight=true;",
        "const value={document_focus:document.hasFocus(),active_element_id:short(document.activeElement&&document.activeElement.id,64),active_is_field:document.activeElement===code,",
        "value_utf16:code.value.length,value_codepoints:Array.from(code.value).length,selection_start:code.selectionStart,selection_end:code.selectionEnd,",
        "counts:{...counts},last_key:lastKey,last_code:lastCode,last_is_composing:lastComposing,last_input_type:lastInputType,abort_controller_supported:typeof AbortController==='function'};",
        "const controller=value.abort_controller_supported?new AbortController():null;const timeout=controller?setTimeout(()=>controller.abort(),2000):null;",
        "Promise.resolve().then(()=>fetch('/ime-diag?value='+encodeURIComponent(JSON.stringify(value)),controller?{signal:controller.signal}:{})).catch(()=>{}).then(()=>{clearTimeout(timeout);diagInFlight=false;if(diagDirty&&diagTimer===null)diagTimer=setTimeout(publishDiagnostic,200)});}",
        "for(const type of ['keydown','keyup','input','beforeinput','compositionstart','compositionend'])code.addEventListener(type,e=>{",
        "counts[type]++;if(type==='keydown'||type==='keyup'){lastKey=short(e.key,32);lastCode=short(e.code,32);if(e.key==='Enter')counts[type==='keydown'?'enter_down':'enter_up']++;}",
        "lastComposing=Boolean(e.isComposing);if(e.inputType)lastInputType=short(e.inputType,48);scheduleDiagnostic()});",
        "for(const type of ['focus','blur']){addEventListener(type,scheduleDiagnostic);code.addEventListener(type,scheduleDiagnostic)}",
        "requestAnimationFrame(()=>{code.focus();scheduleDiagnostic();",
        "const r=code.getBoundingClientRect();fetch('/field?value='+encodeURIComponent(JSON.stringify({x:r.x+r.width/2,y:r.y+r.height/2,innerWidth,innerHeight})));fetch('/ready')});",
        "code.onpointerup=()=>requestAnimationFrame(()=>fetch('/focus?value='+String(document.hasFocus()&&document.activeElement===code)));",
        "const keys=[];for(const type of ['keydown','keyup'])code.addEventListener(type,e=>keys.push({type,key:e.key,code:e.code,ctrl:e.ctrlKey,alt:e.altKey,meta:e.metaKey}));",
        "let inputTimer=null,inputWrites=Promise.resolve();const publishInput=value=>{inputWrites=inputWrites.then(()=>fetch('/input?value='+encodeURIComponent(value)));return inputWrites};",
        "code.oninput=()=>{clearTimeout(inputTimer);inputTimer=setTimeout(()=>{inputTimer=null;publishInput(code.value)},200)};",
        "document.querySelector('#form').onsubmit=e=>{e.preventDefault();clearTimeout(inputTimer);inputTimer=null;const value=code.value;",
        "publishInput(value).then(()=>fetch('/submit?value='+encodeURIComponent(value))).then(()=>{",
        "fetch('/keys?value='+encodeURIComponent(JSON.stringify(keys)));document.title='Loopy Browser Submitted';document.body.style.background='#d5eedc'});};",
        "document.querySelector('#click').onclick=()=>fetch('/click');",
        "addEventListener('scroll',()=>{if(scrollY>10)fetch('/scroll')});</script>'''",
        "class Handler(http.server.BaseHTTPRequestHandler):",
        "    def log_message(self, *args): pass",
        "    def do_GET(self):",
        "        (root / 'last_request').write_text(self.path)",
        "        parsed = urllib.parse.urlsplit(self.path)",
        "        if parsed.path in ('/ready','/field','/focus','/keys','/input','/scroll','/click','/submit','/ime-diag'):",
        "            value = urllib.parse.parse_qs(parsed.query).get('value',['ok'])[0]",
        "            (root / parsed.path[1:]).write_text(value)",
        "            body = b'ok'",
        "        else: body = page",
        "        self.send_response(200); self.send_header('Content-Type','text/html; charset=utf-8')",
        "        self.send_header('Content-Length',str(len(body))); self.end_headers(); self.wfile.write(body)",
        "server = http.server.HTTPServer(('127.0.0.1',0), Handler)",
        "(root / 'port').write_text(str(server.server_port))",
        "server.serve_forever()") + "\n";
}
