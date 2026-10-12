use crate::{jni_session as session, safety::guard};
use std::ffi::c_void;
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_setRefreshRate(
    _: *mut c_void,
    _: *mut c_void,
    token: i64,
    millihz: i32,
) {
    boundary(
        || session::set_refresh_rate(token as u64, millihz as u32),
        || (),
    )
}
fn boundary<T>(operation: impl FnOnce() -> T, fallback: impl FnOnce() -> T) -> T {
    match guard(operation) {
        Ok(value) => value,
        Err(()) => {
            session::failed_boundary();
            fallback()
        }
    }
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_startHeadless(
    env: *mut c_void,
    class: *mut c_void,
    path: *mut c_void,
    width: i32,
    height: i32,
) -> u8 {
    boundary(
        || session::start_headless(env, class, path, width, height),
        || 0,
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_attachSurface(
    env: *mut c_void,
    class: *mut c_void,
    surface: *mut c_void,
) -> i64 {
    boundary(|| session::attach_surface(env, class, surface), || 0)
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_detachSurface(
    env: *mut c_void,
    class: *mut c_void,
    token: i64,
) {
    boundary(|| session::detach_surface(env, class, token), || ())
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_surfaceToken(
    env: *mut c_void,
    class: *mut c_void,
) -> i64 {
    boundary(|| session::surface_token(env, class), || 0)
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_scroll(
    env: *mut c_void,
    class: *mut c_void,
    x: f64,
    y: f64,
    horizontal: f64,
    vertical: f64,
) {
    boundary(
        || session::scroll(env, class, x, y, horizontal, vertical),
        || (),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_start(
    env: *mut c_void,
    class: *mut c_void,
    surface: *mut c_void,
    path: *mut c_void,
) -> u8 {
    boundary(|| session::start(env, class, surface, path), || 0)
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_stop(
    env: *mut c_void,
    class: *mut c_void,
) {
    boundary(|| session::stop(env, class), || ())
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_key(
    env: *mut c_void,
    class: *mut c_void,
    code: i32,
    pressed: u8,
) {
    boundary(|| session::key(env, class, code, pressed), || ())
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_pointer(
    env: *mut c_void,
    class: *mut c_void,
    x: f64,
    y: f64,
    button: i32,
    pressed: u8,
    scroll: f64,
) {
    boundary(
        || session::pointer(env, class, x, y, button, pressed, scroll),
        || (),
    )
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_frameCount(
    env: *mut c_void,
    class: *mut c_void,
) -> i64 {
    boundary(|| session::frame_count(env, class), || 0)
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_diagnostics(
    env: *mut c_void,
    class: *mut c_void,
) -> *mut c_void {
    boundary(
        || session::diagnostics(env, class),
        || session::empty_string(env),
    )
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_setClipboard(
    env: *mut c_void,
    class: *mut c_void,
    text: *mut c_void,
) {
    boundary(|| session::set_clipboard(env, class, text), || ())
}
#[no_mangle]
pub unsafe extern "system" fn Java_dev_loopy_desktop_NativeBridge_getClipboard(
    env: *mut c_void,
    class: *mut c_void,
) -> *mut c_void {
    boundary(
        || session::get_clipboard(env, class),
        || session::empty_string(env),
    )
}
#[no_mangle]
pub extern "system" fn Java_dev_loopy_desktop_NativeBridge_clipboardRevision(
    env: *mut c_void,
    class: *mut c_void,
) -> i64 {
    boundary(|| session::clipboard_revision(env, class), || 0)
}
