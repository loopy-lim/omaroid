use crate::state::{State, Surface, SurfaceData};
use std::io;
use wayland_protocols::xdg::shell::server::{xdg_surface, xdg_toplevel};
use wayland_server::{protocol::wl_output, Resource};

pub fn extent(width: i32, height: i32) -> io::Result<usize> {
    if width <= 0 || height <= 0 {
        return Err(io::Error::other("Surface has no dimensions"));
    }
    (width as usize)
        .checked_mul(height as usize)
        .and_then(|v| v.checked_mul(4))
        .filter(|v| *v <= crate::shm::MAX_FRAME)
        .ok_or_else(|| io::Error::other("Surface extent exceeds 64MiB"))
}

impl State {
    pub fn configure(&mut self, data: &mut Surface) {
        let (Some(top), Some(xdg)) = (&data.top, &data.xdg) else {
            return;
        };
        if !top.is_alive() || !xdg.is_alive() {
            return;
        }
        // A client may ack an older configure before its newest one. Retain all
        // outstanding serials, but bound clients that never acknowledge them.
        if data.configures.len() >= 64 {
            xdg.post_error(xdg_surface::Error::InvalidSerial, "pending configure limit");
            return;
        }
        let serial = self.serial();
        top.configure(
            self.width,
            self.height,
            (xdg_toplevel::State::Activated as u32)
                .to_ne_bytes()
                .to_vec(),
        );
        xdg.configure(serial);
        data.serial = Some(serial);
        data.configures.push_back(serial);
    }

    pub fn refresh_output(&mut self) -> io::Result<()> {
        let revision = self.target.revision();
        self.output_dirty |= revision != self.target_revision;
        self.target_revision = revision;
        let (width, height) = self.target.dimensions();
        if width <= 0 || height <= 0 {
            // Surface transitions can briefly have no drawable extent. Keep the
            // last valid geometry and stop reading/rendering buffers until valid.
            self.output_available = false;
            return Ok(());
        }
        extent(width, height)?;
        self.output_dirty |= !self.output_available;
        self.output_available = true;
        let refresh = self.target.refresh_millihz().clamp(30000, 144100);
        let resized = (width, height) != (self.width, self.height);
        if !resized && refresh == self.refresh_millihz {
            return Ok(());
        }
        (self.width, self.height) = (width, height);
        self.refresh_millihz = refresh;
        self.output_dirty = true;
        for output in self.outputs.iter().filter(|o| o.is_alive()) {
            output.mode(
                wl_output::Mode::Current | wl_output::Mode::Preferred,
                width,
                height,
                self.refresh_millihz as i32,
            );
            if output.version() >= 2 {
                output.done();
            }
        }
        if !resized {
            return Ok(());
        }
        for surface in self.surfaces.clone().iter().filter(|s| s.is_alive()) {
            let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
            // An unmapped xdg surface must first make its own initial commit.
            // Resizing during wlroots' unmap/sync must not configure it early.
            if data.serial.is_some() {
                self.configure(&mut data);
            }
        }
        Ok(())
    }
}
