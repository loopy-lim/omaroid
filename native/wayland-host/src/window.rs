use crate::{pixels::Layout, server::Target, shm::MAX_FRAME};
use std::{
    ffi::{c_char, c_void, CStr},
    io,
};
#[repr(C)]
struct Frame {
    bits: *mut u8,
    width: i32,
    height: i32,
    stride: i32,
}
extern "C" {
    fn loopy_window_release(window: *mut c_void);
    fn loopy_window_width(window: *mut c_void) -> i32;
    fn loopy_window_height(window: *mut c_void) -> i32;
    fn loopy_window_lock(window: *mut c_void, frame: *mut Frame) -> i32;
    fn loopy_window_post(window: *mut c_void) -> i32;
    fn loopy_gles_create(
        window: *mut c_void,
        width: i32,
        height: i32,
        error: *mut c_char,
        capacity: usize,
    ) -> *mut c_void;
    fn loopy_gles_destroy(renderer: *mut c_void);
    fn loopy_gles_begin(renderer: *mut c_void, width: i32, height: i32) -> i32;
    fn loopy_gles_layer(
        renderer: *mut c_void,
        pixels: *const u8,
        width: i32,
        height: i32,
        stride: i32,
        format: i32,
        x: i32,
        y: i32,
    ) -> i32;
    fn loopy_gles_end(renderer: *mut c_void) -> i32;
    fn loopy_gles_info(renderer: *mut c_void) -> *const c_char;
}
pub struct Window {
    native: *mut c_void,
    gles: *mut c_void,
    fallback: Option<String>,
}
impl Window {
    pub fn new(native: *mut c_void) -> Self {
        Self {
            native,
            gles: std::ptr::null_mut(),
            fallback: None,
        }
    }
    fn gpu_scene(
        &mut self,
        width: i32,
        height: i32,
        layers: &[crate::scene::Layer],
    ) -> io::Result<()> {
        if self.gles.is_null() {
            let mut error = [0 as c_char; 256];
            self.gles = unsafe {
                loopy_gles_create(self.native, width, height, error.as_mut_ptr(), error.len())
            };
            if self.gles.is_null() {
                return Err(io::Error::other(
                    unsafe { CStr::from_ptr(error.as_ptr()) }
                        .to_string_lossy()
                        .into_owned(),
                ));
            }
        }
        let mut result = unsafe { loopy_gles_begin(self.gles, width, height) };
        for layer in layers {
            if result != 0 {
                break;
            }
            let layout = &layer.layout;
            result = unsafe {
                loopy_gles_layer(
                    self.gles,
                    layer.bytes.as_ptr().add(layout.offset),
                    layout.width as i32,
                    layout.height as i32,
                    layout.stride as i32,
                    layout.format as i32,
                    layer.x,
                    layer.y,
                )
            };
        }
        if result == 0 {
            result = unsafe { loopy_gles_end(self.gles) };
        }
        if result != 0 {
            if result == -2 {
                return Err(io::Error::other(
                    "GLES fragment highp unavailable above 1024 pixels",
                ));
            }
            return Err(io::Error::other(format!(
                "EGL/GLES render error 0x{result:x}"
            )));
        }
        Ok(())
    }
}
// The NDK window owns a reference, and is used only by the host worker after transfer.
unsafe impl Send for Window {}
impl Drop for Window {
    fn drop(&mut self) {
        unsafe {
            loopy_gles_destroy(self.gles);
            loopy_window_release(self.native);
        }
    }
}
impl Target for Window {
    fn dimensions(&self) -> (i32, i32) {
        unsafe {
            (
                loopy_window_width(self.native),
                loopy_window_height(self.native),
            )
        }
    }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> io::Result<()> {
        let mut frame = Frame {
            bits: std::ptr::null_mut(),
            width: 0,
            height: 0,
            stride: 0,
        };
        let rc = unsafe { loopy_window_lock(self.native, &mut frame) };
        if rc != 0 {
            return Err(io::Error::other(format!("ANativeWindow_lock: {rc}")));
        }
        let size = if frame.width > 0 && frame.height > 0 && frame.stride >= frame.width {
            (frame.stride as usize)
                .checked_mul(frame.height as usize)
                .and_then(|v| v.checked_mul(4))
                .filter(|v| *v <= MAX_FRAME)
        } else {
            None
        };
        let result = match size {
            Some(size) if !frame.bits.is_null() => {
                // ANativeWindow_lock owns this checked writable buffer until post below.
                let target = unsafe { std::slice::from_raw_parts_mut(frame.bits, size) };
                target.fill(0);
                layout
                    .copy_rgba(
                        data,
                        target,
                        frame.width as usize,
                        frame.height as usize,
                        frame.stride as usize * 4,
                    )
                    .map_err(|e| io::Error::other(format!("pixel copy: {e:?}")))
            }
            _ => Err(io::Error::other("invalid native output buffer")),
        };
        let posted = unsafe { loopy_window_post(self.native) };
        result?;
        if posted != 0 {
            return Err(io::Error::other(format!(
                "ANativeWindow_unlockAndPost: {posted}"
            )));
        }
        Ok(())
    }
    fn render_scene(
        &mut self,
        width: i32,
        height: i32,
        layers: &[crate::scene::Layer],
    ) -> io::Result<()> {
        for layer in layers {
            layer.validate()?;
        }
        if self.fallback.is_none() {
            match self.gpu_scene(width, height, layers) {
                Ok(()) => return Ok(()),
                Err(error) => {
                    self.fallback = Some(error.to_string());
                    unsafe {
                        loopy_gles_destroy(self.gles);
                    }
                    self.gles = std::ptr::null_mut();
                }
            }
        }
        let canvas = crate::scene::compose(width, height, layers)?;
        let layout = Layout::checked(0, width, height, width * 4, 0, canvas.len())
            .map_err(|_| io::Error::other("invalid CPU fallback extent"))?;
        self.render(&layout, &canvas)
    }
    fn renderer_info(&self) -> String {
        if let Some(reason) = &self.fallback {
            return format!("renderer=cpu reason={reason}");
        }
        if self.gles.is_null() {
            return "renderer=pending".into();
        }
        unsafe { CStr::from_ptr(loopy_gles_info(self.gles)) }
            .to_string_lossy()
            .into_owned()
    }
}
