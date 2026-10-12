use crate::{
    display_target::{DisplayControl, DisplayTarget},
    input_queue::{Event as Input, Inbox, DESKTOP_INPUT_CAPACITY},
    server::Host,
    window::Window,
};
use std::{
    ffi::{c_char, c_void, CStr},
    path::{Path, PathBuf},
    sync::{
        atomic::{AtomicBool, AtomicU64, Ordering},
        Arc, Mutex, OnceLock,
    },
    thread::{self, JoinHandle},
    time::Duration,
};
extern "C" {
    fn loopy_window_from_surface(env: *mut c_void, surface: *mut c_void) -> *mut c_void;
    fn loopy_jni_path(
        env: *mut c_void,
        path: *mut c_void,
        output: *mut c_char,
        capacity: i32,
    ) -> i32;
    fn loopy_jni_utf16_length(env: *mut c_void, text: *mut c_void) -> i32;
    fn loopy_jni_utf16_copy(
        env: *mut c_void,
        text: *mut c_void,
        output: *mut u16,
        length: i32,
    ) -> i32;
    fn loopy_jni_utf16_string(env: *mut c_void, text: *const u16, length: i32) -> *mut c_void;
}
struct Session {
    stop: Arc<AtomicBool>,
    input: Arc<Inbox>,
    worker: JoinHandle<()>,
    clipboard: Arc<Mutex<Option<String>>>,
    output: DisplayControl,
}
static LIFECYCLE: Mutex<()> = Mutex::new(());
static SESSION: OnceLock<Mutex<Option<Session>>> = OnceLock::new();
static STATUS: OnceLock<Mutex<String>> = OnceLock::new();
static CLIPBOARD: OnceLock<Arc<Mutex<crate::selection::Content>>> = OnceLock::new();
fn clipboard_store() -> &'static Arc<Mutex<crate::selection::Content>> {
    CLIPBOARD.get_or_init(|| Arc::new(Mutex::new(crate::selection::Content::default())))
}
static FRAMES: AtomicU64 = AtomicU64::new(0);
fn status(text: String) {
    *STATUS
        .get_or_init(|| Mutex::new("stopped".into()))
        .lock()
        .unwrap_or_else(|error| error.into_inner()) = text;
}
fn shutdown() {
    let mut session = SESSION
        .get_or_init(|| Mutex::new(None))
        .lock()
        .unwrap_or_else(|error| error.into_inner());
    if let Some(session) = session.take() {
        session.stop.store(true, Ordering::Release);
        let _ = session.worker.join();
    }
    status("stopped".into());
}
fn input(input: Input) {
    if let Some(session) = SESSION
        .get_or_init(|| Mutex::new(None))
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .as_ref()
    {
        session
            .input
            .push_attached(input, || session.output.token());
    }
}
pub fn set_refresh_rate(token: u64, millihz: u32) {
    let sessions = crate::safety::lock(SESSION.get_or_init(|| Mutex::new(None)));
    if let Some(session) = sessions.as_ref() {
        session.output.refresh_rate(token, millihz);
    }
}
pub unsafe fn start(
    env: *mut c_void,
    _: *mut c_void,
    surface: *mut c_void,
    path: *mut c_void,
) -> u8 {
    let _lifecycle = crate::safety::lock(&LIFECYCLE);
    shutdown();
    FRAMES.store(0, Ordering::Release);
    let Some(path) = socket_path(env, path) else {
        return 0;
    };
    let raw = loopy_window_from_surface(env, surface);
    if raw.is_null() {
        status("Android Surface unavailable".into());
        return 0;
    }
    match DisplayTarget::attached(Box::new(Window::new(raw))) {
        Ok((target, output)) => launch(&path, target, output),
        Err(error) => {
            status(format!("Surface attach failed: {error}"));
            0
        }
    }
}
unsafe fn socket_path(env: *mut c_void, path: *mut c_void) -> Option<PathBuf> {
    let mut bytes = [0 as c_char; 1024];
    if loopy_jni_path(env, path, bytes.as_mut_ptr(), bytes.len() as i32) == 0 {
        status("invalid socket path".into());
        return None;
    }
    let Ok(path) = CStr::from_ptr(bytes.as_ptr()).to_str() else {
        status("socket path encoding".into());
        return None;
    };
    Some(PathBuf::from(path))
}
pub unsafe fn start_headless(
    env: *mut c_void,
    _: *mut c_void,
    path: *mut c_void,
    width: i32,
    height: i32,
) -> u8 {
    let _lifecycle = crate::safety::lock(&LIFECYCLE);
    shutdown();
    FRAMES.store(0, Ordering::Release);
    let Some(path) = socket_path(env, path) else {
        return 0;
    };
    match DisplayTarget::headless(width, height) {
        Ok((target, output)) => launch(&path, target, output),
        Err(error) => {
            status(format!("Headless start failed: {error}"));
            0
        }
    }
}
pub unsafe fn attach_surface(env: *mut c_void, _: *mut c_void, surface: *mut c_void) -> i64 {
    let _lifecycle = crate::safety::lock(&LIFECYCLE);
    let output = {
        let sessions = crate::safety::lock(SESSION.get_or_init(|| Mutex::new(None)));
        let Some(session) = sessions.as_ref().filter(|s| !s.worker.is_finished()) else {
            return 0;
        };
        session.output.clone()
    };
    let raw = loopy_window_from_surface(env, surface);
    if raw.is_null() {
        return 0;
    }
    output.attach(Box::new(Window::new(raw))).unwrap_or(0) as i64
}
pub fn detach_surface(_: *mut c_void, _: *mut c_void, token: i64) {
    let _lifecycle = crate::safety::lock(&LIFECYCLE);
    let sessions = crate::safety::lock(SESSION.get_or_init(|| Mutex::new(None)));
    if let Some(session) = sessions.as_ref() {
        if session.output.detach(token as u64) {
            session.input.reset();
        }
    }
}
pub fn surface_token(_: *mut c_void, _: *mut c_void) -> i64 {
    let sessions = crate::safety::lock(SESSION.get_or_init(|| Mutex::new(None)));
    sessions
        .as_ref()
        .filter(|s| !s.worker.is_finished())
        .map(|s| s.output.token() as i64)
        .unwrap_or(0)
}
fn launch(path: &Path, target: DisplayTarget, output: DisplayControl) -> u8 {
    let input = Arc::new(Inbox::new(DESKTOP_INPUT_CAPACITY));
    let mut host = match Host::with_input_queue(path, Box::new(target), input.clone()) {
        Ok(host) => host,
        Err(e) => {
            status(format!("Wayland start failed: {e}"));
            return 0;
        }
    };
    host.state.clipboard.store = clipboard_store().clone();
    let initial = clipboard_store()
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .text();
    host.set_clipboard(initial);
    let clipboard = Arc::new(Mutex::new(None::<String>));
    let clipboard_worker = clipboard.clone();
    let input_worker = input.clone();
    let stop = Arc::new(AtomicBool::new(false));
    let stop_worker = stop.clone();
    let output_worker = output.clone();
    status("running: clients=0 frames=0".into());
    let worker = match thread::Builder::new()
        .name("loopy-wayland".into())
        .spawn(move || {
            if crate::safety::guard(|| {
                status("running: clients=0 frames=0".into());
                while !stop_worker.load(Ordering::Acquire) {
                    let attached = output_worker.token() != 0;
                    if let Some(text) = clipboard_worker
                        .lock()
                        .unwrap_or_else(|error| error.into_inner())
                        .take()
                    {
                        host.set_clipboard(text);
                    }
                    let batch = input_worker.take_attached(|| output_worker.token());
                    if batch.reset {
                        host.clear_input();
                    }
                    for event in batch.events {
                        match event {
                            Input::Key(key, pressed) => host.key(key, pressed),
                            Input::Pointer(x, y, button, pressed, scroll) => {
                                host.pointer(x, y, button, pressed, scroll)
                            }
                            Input::Scroll(x, y, horizontal, vertical) => {
                                host.scroll(x, y, horizontal, vertical)
                            }
                        }
                    }
                    let frames_before = host.frames();
                    if let Err(e) = host.tick() {
                        status(format!("Wayland failed: {e}"));
                        return;
                    }
                    if attached && output_worker.token() == 0 { host.clear_input(); }
                    FRAMES.store(host.frames(), Ordering::Release);
                    let (input_counts, pending_input) = input_worker.metrics();
                    status(format!(
                        "running: commits={} frames={} output={} surfaceError={} clipboard={} disconnect={} input(offered={},drained={},dropped={},coalesced={},overflows={},resets={},peak={},pending={}) {}",
                        host.state.commits,
                        host.frames(),
                        if output_worker.token() == 0 { "headless" } else { "attached" },
                        output_worker.error(),
                        host.clipboard_error(),
                        host.client_error(),
                        input_counts.offered, input_counts.drained, input_counts.dropped, input_counts.coalesced,
                        input_counts.overflows, input_counts.resets, input_counts.peak, pending_input,
                        output_worker.renderer_info()
                    ));
                    let remaining = host.frame_wait();
                    let delay = if remaining.is_zero() && host.frames() == frames_before {
                        Duration::from_millis(4)
                    } else {
                        remaining.min(Duration::from_millis(4))
                    };
                    // New keys/buttons wake immediately; animation polls align with
                    // the current output period instead of quantizing it to 4 ms.
                    input_worker.wait(delay);
                }
                host.clear_input();
            })
            .is_err()
            {
                status("Wayland worker recovered a panic".into());
            }
        }) {
        Ok(worker) => worker,
        Err(error) => {
            status(format!("Wayland worker start failed: {error}"));
            return 0;
        }
    };
    *SESSION
        .get_or_init(|| Mutex::new(None))
        .lock()
        .unwrap_or_else(|error| error.into_inner()) = Some(Session {
        stop,
        input,
        worker,
        clipboard,
        output,
    });
    1
}
pub fn stop(_: *mut c_void, _: *mut c_void) {
    let _lifecycle = crate::safety::lock(&LIFECYCLE);
    shutdown();
}
pub fn key(_: *mut c_void, _: *mut c_void, code: i32, pressed: u8) {
    if code >= 0 {
        input(Input::Key(code as u32, pressed != 0));
    }
}
pub fn pointer(
    _: *mut c_void,
    _: *mut c_void,
    x: f64,
    y: f64,
    button: i32,
    pressed: u8,
    scroll: f64,
) {
    input(Input::Pointer(
        x,
        y,
        button.max(0) as u32,
        pressed != 0,
        scroll,
    ));
}
pub fn scroll(_: *mut c_void, _: *mut c_void, x: f64, y: f64, horizontal: f64, vertical: f64) {
    input(Input::Scroll(x, y, horizontal, vertical));
}
pub fn frame_count(_: *mut c_void, _: *mut c_void) -> i64 {
    FRAMES.load(Ordering::Acquire) as i64
}
pub unsafe fn diagnostics(env: *mut c_void, _: *mut c_void) -> *mut c_void {
    let text = STATUS
        .get_or_init(|| Mutex::new("stopped".into()))
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .replace('\0', "?");
    jni_string(env, &text)
}

unsafe fn jni_string(env: *mut c_void, text: &str) -> *mut c_void {
    let utf16: Vec<u16> = text.encode_utf16().collect();
    loopy_jni_utf16_string(env, utf16.as_ptr(), utf16.len() as i32)
}
pub unsafe fn set_clipboard(env: *mut c_void, _: *mut c_void, text: *mut c_void) {
    let length = loopy_jni_utf16_length(env, text);
    if length < 0 || length as usize > crate::selection::TEXT_LIMIT {
        return;
    }
    let mut utf16 = vec![0u16; length as usize];
    if loopy_jni_utf16_copy(env, text, utf16.as_mut_ptr(), length) == 0 {
        return;
    }
    let Some(text) = crate::selection::text_from_utf16(&utf16) else {
        return;
    };
    clipboard_store()
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .update(text.clone());
    if let Some(session) = SESSION
        .get_or_init(|| Mutex::new(None))
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .as_ref()
    {
        *session
            .clipboard
            .lock()
            .unwrap_or_else(|error| error.into_inner()) = Some(text);
    }
}
pub unsafe fn get_clipboard(env: *mut c_void, _: *mut c_void) -> *mut c_void {
    let text = clipboard_store()
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .text();
    jni_string(env, &text)
}
pub fn clipboard_revision(_: *mut c_void, _: *mut c_void) -> i64 {
    clipboard_store()
        .lock()
        .unwrap_or_else(|error| error.into_inner())
        .revision() as i64
}

pub fn failed_boundary() {
    status("native boundary recovered a panic".into());
}
pub unsafe fn empty_string(env: *mut c_void) -> *mut c_void {
    jni_string(env, "")
}
