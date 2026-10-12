use crate::{pixels::Layout, state::State};
use std::{
    io,
    path::Path,
    sync::{
        atomic::{AtomicBool, AtomicUsize, Ordering},
        Arc, Mutex,
    },
};
use wayland_protocols::xdg::shell::server::xdg_wm_base;
use wayland_server::{
    backend::{ClientData, ClientId, DisconnectReason},
    protocol::{
        wl_compositor, wl_data_device_manager, wl_output, wl_seat, wl_shm, wl_subcompositor,
    },
    Display, ListeningSocket, Resource,
};
pub trait Target: Send {
    fn dimensions(&self) -> (i32, i32);
    fn refresh_millihz(&self) -> u32 {
        60000
    }
    fn revision(&self) -> u64 {
        0
    }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> io::Result<()>;
    fn render_scene(
        &mut self,
        width: i32,
        height: i32,
        layers: &[crate::scene::Layer],
    ) -> io::Result<()> {
        let canvas = crate::scene::compose(width, height, layers)?;
        let layout = Layout::checked(0, width, height, width * 4, 0, canvas.len())
            .map_err(|_| io::Error::other("invalid output extent"))?;
        self.render(&layout, &canvas)
    }
    fn renderer_info(&self) -> String {
        "renderer=cpu".into()
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    use crate::state::{Surface, SurfaceData};
    use std::{fs::OpenOptions, os::unix::net::UnixStream};
    use wayland_protocols::xdg::shell::server::xdg_surface::XdgSurface;
    use wayland_server::protocol::{wl_buffer::WlBuffer, wl_surface::WlSurface};
    struct Memory;
    impl Target for Memory {
        fn dimensions(&self) -> (i32, i32) {
            (2, 1)
        }
        fn render(&mut self, _: &Layout, _: &[u8]) -> io::Result<()> {
            Ok(())
        }
    }
    #[test]
    fn dropping_host_breaks_surface_role_cycles_and_closes_shm_owners() {
        let path =
            std::env::temp_dir().join(format!("loopy-drop-test-{}.sock", std::process::id()));
        let mut host = Host::new(&path, Box::new(Memory)).unwrap();
        let mut handle = host.display.handle();
        let (server, _peer) = UnixStream::pair().unwrap();
        let client = handle.insert_client(server, Arc::new(())).unwrap();
        let data = Arc::new(Mutex::new(Surface::default()));
        let surface = client
            .create_resource::<WlSurface, SurfaceData, State>(&handle, 4, data.clone())
            .unwrap();
        let xdg = client
            .create_resource::<XdgSurface, WlSurface, State>(&handle, 1, surface.clone())
            .unwrap();
        data.lock().unwrap().xdg = Some(xdg);
        let file_path = path.with_extension("pixels");
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create_new(true)
            .open(&file_path)
            .unwrap();
        std::fs::remove_file(file_path).unwrap();
        file.set_len(4).unwrap();
        let pool = crate::shm::Pool::new(file, 4).unwrap();
        let pool_probe = Arc::downgrade(&pool);
        let buffer = Arc::new(crate::shm::Buffer {
            pool,
            layout: Layout::checked(0, 1, 1, 4, 0, 4).unwrap(),
        });
        data.lock().unwrap().current = Some(
            client
                .create_resource::<WlBuffer, _, State>(&handle, 1, buffer)
                .unwrap(),
        );
        host.state.surfaces.push(surface);
        drop(data);
        drop(client);
        drop(handle);
        drop(host);
        assert!(
            pool_probe.upgrade().is_none(),
            "Surface→role→Surface must not retain shm FDs after stop"
        );
    }
}
#[derive(Default)]
struct Diagnostics {
    error: Mutex<String>,
    clients: AtomicUsize,
}
struct ClientInfo {
    diagnostics: Arc<Diagnostics>,
    active: AtomicBool,
    input_queue: Option<Arc<crate::input_queue::Inbox>>,
}
impl ClientData for ClientInfo {
    fn initialized(&self, _: ClientId) {
        self.active.store(true, Ordering::Release);
        self.diagnostics.clients.fetch_add(1, Ordering::AcqRel);
    }
    fn disconnected(&self, client: ClientId, reason: DisconnectReason) {
        if let Some(queue) = &self.input_queue {
            queue.client_disconnected(client);
        }
        if self.active.swap(false, Ordering::AcqRel) {
            self.diagnostics.clients.fetch_sub(1, Ordering::AcqRel);
        }
        *self
            .diagnostics
            .error
            .lock()
            .unwrap_or_else(|e| e.into_inner()) = format!("{reason:?}");
    }
}
pub struct Host {
    display: Display<State>,
    socket: ListeningSocket,
    diagnostics: Arc<Diagnostics>,
    pub(crate) state: State,
}
impl Drop for Host {
    fn drop(&mut self) {
        // Backend destruction does not dispatch every protocol destructor. Break role cycles
        // while all surface userdata is still reachable, including after a worker panic.
        for surface in &self.state.surfaces {
            if let Some(data) = surface.data::<crate::state::SurfaceData>() {
                *crate::safety::lock(data) = crate::state::Surface::default();
            }
        }
    }
}
impl Host {
    /// Bind attached input to the focused client before accepting any clients.
    /// Plain Host/Inbox construction remains available for unscoped callers.
    pub fn with_input_queue(
        path: &Path,
        target: Box<dyn Target>,
        input: Arc<crate::input_queue::Inbox>,
    ) -> io::Result<Self> {
        let mut host = Self::new(path, target)?;
        input.require_client();
        host.state.input_queue = Some(input);
        Ok(host)
    }
    pub fn new(path: &Path, target: Box<dyn Target>) -> io::Result<Self> {
        let display = Display::<State>::new().map_err(|e| io::Error::other(e.to_string()))?;
        let handle = display.handle();
        let (w, h) = target.dimensions();
        crate::output::extent(w, h)?;
        let socket = ListeningSocket::bind_absolute(path.to_path_buf())
            .map_err(|e| io::Error::other(e.to_string()))?;
        handle.create_global::<State, wl_compositor::WlCompositor, _>(4, ());
        handle.create_global::<State, wl_shm::WlShm, _>(1, ());
        handle.create_global::<State, xdg_wm_base::XdgWmBase, _>(1, ());
        handle.create_global::<State, wl_output::WlOutput, _>(2, ());
        handle.create_global::<State, wl_seat::WlSeat, _>(5, ());
        handle.create_global::<State, wl_subcompositor::WlSubcompositor, _>(1, ());
        handle.create_global::<State, wl_data_device_manager::WlDataDeviceManager, _>(3, ());
        Ok(Self {
            display,
            socket,
            diagnostics: Arc::new(Diagnostics::default()),
            state: State::new(target, path.parent().unwrap().to_path_buf(), (w, h)),
        })
    }
    pub fn tick(&mut self) -> io::Result<()> {
        self.state.refresh_output()?;
        if let Some(stream) = self.socket.accept()? {
            if self.diagnostics.clients.load(Ordering::Acquire) >= crate::limits::CLIENTS {
                *self
                    .diagnostics
                    .error
                    .lock()
                    .unwrap_or_else(|e| e.into_inner()) = "Wayland client limit".into();
            } else {
                self.display.handle().insert_client(
                    stream,
                    Arc::new(ClientInfo {
                        diagnostics: self.diagnostics.clone(),
                        active: AtomicBool::new(false),
                        input_queue: self.state.input_queue.clone(),
                    }),
                )?;
            }
        }
        let previous_focus = self.state.focus.clone();
        self.display.dispatch_clients(&mut self.state)?;
        crate::limits::enforce(&self.display.handle());
        // A display swap can wait for Surface backpressure. Deliver queued input
        // first so the guest can handle the key while this frame is presented.
        self.display.flush_clients()?;
        self.state.render()?;
        if previous_focus != self.state.focus {
            self.state.send_selection(&self.display.handle());
        }
        self.state.clipboard.tick();
        self.display.flush_clients()?;
        Ok(())
    }
    pub fn frames(&self) -> u64 {
        self.state.frames
    }
    pub fn frame_wait(&self) -> std::time::Duration {
        self.state
            .frame_interval()
            .saturating_sub(self.state.last_frame.elapsed())
    }
    pub fn key(&mut self, key: u32, pressed: bool) {
        self.state.key(key, pressed);
    }
    pub fn pointer(&mut self, x: f64, y: f64, button: u32, pressed: bool, scroll: f64) {
        self.state.pointer(x, y, button, pressed, scroll);
    }
    pub fn scroll(&mut self, x: f64, y: f64, horizontal: f64, vertical: f64) {
        self.state.scroll(x, y, horizontal, vertical);
    }
    pub fn clear_input(&mut self) {
        self.state.clear_input();
    }
    pub fn set_clipboard(&mut self, text: String) {
        self.state.android_clipboard(text, &self.display.handle());
    }
    pub fn clipboard_text(&self) -> String {
        crate::safety::lock(&self.state.clipboard.store).text()
    }
    pub fn clipboard_revision(&self) -> u64 {
        crate::safety::lock(&self.state.clipboard.store).revision()
    }
    pub fn clipboard_error(&self) -> &str {
        self.state.clipboard.error
    }
    pub fn client_error(&self) -> String {
        self.diagnostics
            .error
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .clone()
    }
}
