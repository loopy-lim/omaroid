use crate::{output::extent, pixels::Layout, safety::lock, server::Target};
use std::{
    io,
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc, Mutex,
    },
};

static NEXT_TOKEN: AtomicU64 = AtomicU64::new(1);
fn next_token() -> u64 {
    NEXT_TOKEN.fetch_add(1, Ordering::Relaxed)
}
struct Output {
    window: Option<Box<dyn Target>>,
    size: (i32, i32),
    token: u64,
    revision: u64,
    error: String,
    refresh_millihz: u32,
}
impl Output {
    fn recover(&mut self, result: io::Result<()>, published_token: &AtomicU64) {
        if let Err(error) = result {
            // A Surface can be abandoned before Android delivers its detach callback.
            published_token.store(0, Ordering::Release);
            self.token = 0;
            self.window = None;
            self.revision = next_token();
            self.error = error.to_string().chars().take(256).collect();
        }
    }
}
struct Shared {
    output: Mutex<Output>,
    // Input admission and Activity attachment checks must not wait for a swap.
    token: AtomicU64,
}
pub struct DisplayTarget(Arc<Shared>);
#[derive(Clone)]
pub struct DisplayControl(Arc<Shared>);
impl DisplayTarget {
    pub fn headless(width: i32, height: i32) -> io::Result<(Self, DisplayControl)> {
        extent(width, height)?;
        let output = Arc::new(Shared {
            output: Mutex::new(Output {
                window: None,
                size: (width, height),
                token: 0,
                revision: next_token(),
                error: String::new(),
                refresh_millihz: 60000,
            }),
            token: AtomicU64::new(0),
        });
        Ok((Self(output.clone()), DisplayControl(output)))
    }
    pub fn attached(window: Box<dyn Target>) -> io::Result<(Self, DisplayControl)> {
        let (width, height) = window.dimensions();
        let (target, control) = Self::headless(width, height)?;
        control.attach(window)?;
        Ok((target, control))
    }
}
impl DisplayControl {
    pub fn refresh_rate(&self, token: u64, millihz: u32) -> bool {
        if !(30000..=144100).contains(&millihz) {
            return false;
        }
        let mut output = lock(&self.0.output);
        if token == 0 || output.token != token {
            return false;
        }
        output.refresh_millihz = millihz;
        true
    }
    pub fn token(&self) -> u64 {
        self.0.token.load(Ordering::Acquire)
    }
    pub fn attach(&self, window: Box<dyn Target>) -> io::Result<u64> {
        let size = window.dimensions();
        extent(size.0, size.1)?;
        let mut output = lock(&self.0.output);
        let token = next_token();
        output.window = Some(window);
        output.refresh_millihz = 60000;
        output.size = size;
        output.token = token;
        output.revision = token;
        output.error.clear();
        self.0.token.store(token, Ordering::Release);
        Ok(token)
    }
    pub fn detach(&self, token: u64) -> bool {
        let mut output = lock(&self.0.output);
        if token == 0 || output.token != token {
            return false;
        }
        self.0.token.store(0, Ordering::Release);
        output.token = 0;
        output.window = None;
        output.revision = next_token();
        true
    }
    pub fn error(&self) -> String {
        lock(&self.0.output).error.clone()
    }
    pub fn renderer_info(&self) -> String {
        lock(&self.0.output)
            .window
            .as_ref()
            .map(|w| w.renderer_info())
            .unwrap_or_else(|| "renderer=headless".into())
    }
}
impl Target for DisplayTarget {
    fn refresh_millihz(&self) -> u32 {
        lock(&self.0.output).refresh_millihz
    }
    fn dimensions(&self) -> (i32, i32) {
        let mut output = lock(&self.0.output);
        if let Some(window) = &output.window {
            let size = window.dimensions();
            if extent(size.0, size.1).is_ok() {
                output.size = size;
            } else {
                // An abandoned BufferQueue may report zero/error dimensions. Keep
                // safe geometry and request a draw so its producer failure reaches
                // recover(), even when the guest's retained scene is unchanged.
                output.revision = next_token();
            }
        }
        output.size
    }
    fn revision(&self) -> u64 {
        lock(&self.0.output).revision
    }
    fn render(&mut self, layout: &Layout, bytes: &[u8]) -> io::Result<()> {
        let mut output = lock(&self.0.output);
        let result = match &mut output.window {
            Some(window) => window.render(layout, bytes),
            None => Ok(()), // State retains bounded snapshots and services frame callbacks.
        };
        output.recover(result, &self.0.token);
        Ok(())
    }
    fn render_scene(
        &mut self,
        width: i32,
        height: i32,
        layers: &[crate::scene::Layer],
    ) -> io::Result<()> {
        let mut output = lock(&self.0.output);
        let result = match &mut output.window {
            Some(window) => window.render_scene(width, height, layers),
            None => Ok(()), // No CPU canvas allocation while detached.
        };
        output.recover(result, &self.0.token);
        Ok(())
    }
}
