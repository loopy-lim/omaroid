use crate::{pixels::Layout, server::Target};
use std::{
    collections::{BTreeSet, VecDeque},
    io,
    path::PathBuf,
    sync::{Arc, Mutex, Weak},
    time::Instant,
};
use wayland_protocols::xdg::shell::server::{xdg_surface::XdgSurface, xdg_toplevel::XdgToplevel};
use wayland_server::backend::ClientId;
use wayland_server::{
    protocol::{
        wl_buffer::WlBuffer, wl_callback::WlCallback, wl_data_device::WlDataDevice,
        wl_keyboard::WlKeyboard, wl_output::WlOutput, wl_pointer::WlPointer, wl_surface::WlSurface,
    },
    Resource,
};
#[derive(Default)]
pub struct Surface {
    pub pending: Option<Option<WlBuffer>>,
    pub current: Option<WlBuffer>,
    pub waiting: Vec<WlCallback>,
    pub callbacks: Vec<WlCallback>,
    pub dirty: bool,
    pub busy: bool,
    pub xdg: Option<XdgSurface>,
    pub top: Option<XdgToplevel>,
    pub serial: Option<u32>,
    pub configures: VecDeque<u32>,
    pub acked: bool,
    pub entered: bool,
    pub parent: Option<WlSurface>,
    pub synced: bool,
    pub ready: bool,
    pub position: (i32, i32),
    pub pending_position: Option<(i32, i32)>,
    pub below_parent: bool,
    pub cursor_role: bool,
    pub image: Option<(Layout, Arc<[u8]>)>,
}
pub type SurfaceData = Arc<Mutex<Surface>>;
pub struct State {
    pub target: Box<dyn Target>,
    pub width: i32,
    pub height: i32,
    pub output_available: bool,
    pub output_dirty: bool,
    pub target_revision: u64,
    pub refresh_millihz: u32,
    pub surfaces: Vec<WlSurface>,
    pub pools: Vec<Weak<crate::shm::Pool>>,
    pub outputs: Vec<WlOutput>,
    pub keymap_dir: PathBuf,
    pub keyboards: Vec<WlKeyboard>,
    pub pointers: Vec<WlPointer>,
    pub focus: Option<WlSurface>,
    pub input_queue: Option<Arc<crate::input_queue::Inbox>>,
    pub cursor: Option<crate::cursor::Cursor>,
    pub pointer_position: (i32, i32),
    pub devices: Vec<WlDataDevice>,
    pub selection: Option<crate::selection::Selection>,
    pub clipboard: crate::selection::Clipboard,
    pub buttons: BTreeSet<u32>,
    pub pressed: BTreeSet<u32>,
    pub caps: bool,
    pub numlock: bool,
    pub sequence: u32,
    pub input_serials: VecDeque<(ClientId, u32)>,
    pub started: Instant,
    pub last_frame: Instant,
    pub frames: u64,
    pub commits: u64,
}
impl State {
    pub fn new(target: Box<dyn Target>, keymap_dir: PathBuf, size: (i32, i32)) -> Self {
        let target_revision = target.revision();
        let refresh_millihz = target.refresh_millihz().clamp(30000, 144100);
        Self {
            target,
            width: size.0,
            height: size.1,
            output_available: true,
            output_dirty: false,
            target_revision,
            refresh_millihz,
            keymap_dir,
            surfaces: vec![],
            pools: vec![],
            outputs: vec![],
            keyboards: vec![],
            pointers: vec![],
            focus: None,
            input_queue: None,
            cursor: None,
            pointer_position: (0, 0),
            devices: vec![],
            selection: None,
            clipboard: crate::selection::Clipboard::default(),
            buttons: BTreeSet::new(),
            pressed: BTreeSet::new(),
            caps: false,
            numlock: false,
            sequence: 0,
            input_serials: VecDeque::new(),
            started: Instant::now(),
            last_frame: Instant::now(),
            frames: 0,
            commits: 0,
        }
    }
    pub fn serial(&mut self) -> u32 {
        self.sequence = self.sequence.wrapping_add(1);
        self.sequence
    }
    pub fn allow_request(
        &mut self,
        client: &wayland_server::Client,
        handle: &wayland_server::DisplayHandle,
        resource: &impl Resource,
    ) -> bool {
        crate::limits::allow(client, handle, resource)
    }
    pub fn input_serial(&mut self) -> u32 {
        let serial = self.serial();
        if let Some(client) = self.focus.as_ref().and_then(Resource::client) {
            if self.input_serials.len() >= 64 {
                self.input_serials.pop_front();
            }
            self.input_serials.push_back((client.id(), serial));
        }
        serial
    }
    pub fn time(&self) -> u32 {
        self.started.elapsed().as_millis() as u32
    }
    pub fn latch_children(&mut self, parent: &WlSurface) {
        let children: Vec<_> = self
            .surfaces
            .iter()
            .filter(|s| {
                s.data::<SurfaceData>()
                    .unwrap()
                    .lock()
                    .unwrap()
                    .parent
                    .as_ref()
                    == Some(parent)
            })
            .cloned()
            .collect();
        for child in children {
            let mut data = child.data::<SurfaceData>().unwrap().lock().unwrap();
            data.ready = true;
            if let Some(position) = data.pending_position.take() {
                self.output_dirty |= data.position != position;
                data.position = position
            }
            drop(data);
            self.latch_children(&child);
        }
    }
    pub fn render(&mut self) -> io::Result<()> {
        if !self.output_available || self.last_frame.elapsed() < self.frame_interval() {
            return Ok(());
        }
        let frame_started = Instant::now();
        self.surfaces.retain(Resource::is_alive);
        self.outputs.retain(Resource::is_alive);
        self.keyboards.retain(Resource::is_alive);
        self.pointers.retain(Resource::is_alive);
        self.devices.retain(Resource::is_alive);
        let surfaces = self.surfaces.clone();
        let mut changed = self.output_dirty;
        for surface in &surfaces {
            let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
            if data.parent.is_some() && data.synced && !data.ready {
                continue;
            }
            // Aquamarine may commit a cursor before set_cursor arrives. Retain
            // ownership of that buffer until the surface receives its role.
            if data.xdg.is_none() && data.parent.is_none() && !data.cursor_role {
                continue;
            }
            if data.dirty {
                if let Some(buffer) = data.current.clone().filter(|b| b.is_alive() && data.busy) {
                    let shm = buffer.data::<Arc<crate::shm::Buffer>>().unwrap();
                    if (data.top.is_some() && data.acked)
                        || data.parent.is_some()
                        || data.cursor_role
                    {
                        let used: usize = surfaces
                            .iter()
                            .filter(|s| *s != surface)
                            .map(|s| {
                                s.data::<SurfaceData>()
                                    .unwrap()
                                    .lock()
                                    .unwrap()
                                    .image
                                    .as_ref()
                                    .map(|(_, v)| v.len())
                                    .unwrap_or(0)
                            })
                            .sum();
                        let layout = shm.pixel_layout();
                        if layout.end().unwrap_or(usize::MAX)
                            > crate::shm::MAX_FRAME.saturating_sub(used)
                        {
                            return Err(io::Error::other("retained shm frames exceed 64MiB"));
                        }
                        data.image = Some((layout, shm.snapshot()?.into()));
                        changed = true;
                    }
                    buffer.release();
                } else if data.current.is_none() {
                    changed |= data.image.take().is_some();
                }
                data.busy = false;
                data.dirty = false;
                data.ready = false;
            }
        }
        let mapped = surfaces
            .iter()
            .find(|s| {
                let data = s.data::<SurfaceData>().unwrap().lock().unwrap();
                data.top.is_some() && data.image.is_some()
            })
            .cloned();
        if changed {
            if let Some(surface) = &mapped {
                let (w, h) = (self.width, self.height);
                let mut layers = Vec::new();
                self.scene(surface, &surfaces, &mut layers, 0, 0, 0);
                if let Some(cursor) = self.cursor_layer() {
                    layers.push(cursor);
                }
                self.target.render_scene(w, h, &layers)?;
                self.output_dirty = false;
                self.frames += 1;
                self.last_frame = frame_started;
                let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
                if !data.entered {
                    for output in &self.outputs {
                        if output.client().map(|c| c.id()) == surface.client().map(|c| c.id()) {
                            surface.enter(output)
                        }
                    }
                    data.entered = true;
                }
                drop(data);
                self.focus_surface(surface);
            }
        }
        for surface in &surfaces {
            let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
            if data.dirty {
                continue;
            }
            for callback in data.callbacks.drain(..) {
                if callback.is_alive() {
                    callback.done(self.time());
                    self.last_frame = frame_started;
                }
            }
        }
        Ok(())
    }
    pub fn frame_interval(&self) -> std::time::Duration {
        std::time::Duration::from_nanos(1_000_000_000_000 / self.refresh_millihz as u64)
    }
    fn scene(
        &self,
        surface: &WlSurface,
        surfaces: &[WlSurface],
        layers: &mut Vec<crate::scene::Layer>,
        x: i32,
        y: i32,
        depth: u8,
    ) {
        if depth > 16 {
            return;
        }
        let data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
        drop(data);
        self.scene_children(surface, surfaces, layers, x, y, depth, true);
        let data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
        if let Some((layout, bytes)) = &data.image {
            layers.push(crate::scene::Layer {
                layout: layout.clone(),
                bytes: bytes.clone(),
                x,
                y,
            });
        }
        drop(data);
        self.scene_children(surface, surfaces, layers, x, y, depth, false);
    }
    fn scene_children(
        &self,
        surface: &WlSurface,
        surfaces: &[WlSurface],
        layers: &mut Vec<crate::scene::Layer>,
        x: i32,
        y: i32,
        depth: u8,
        below: bool,
    ) {
        for child in surfaces {
            let data = child.data::<SurfaceData>().unwrap().lock().unwrap();
            if data.parent.as_ref() != Some(surface) || data.below_parent != below {
                continue;
            }
            let (cx, cy) = data.position;
            drop(data);
            self.scene(
                child,
                surfaces,
                layers,
                x.saturating_add(cx),
                y.saturating_add(cy),
                depth + 1,
            );
        }
    }
}
