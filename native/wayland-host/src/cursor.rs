use crate::state::{State, SurfaceData};
use std::sync::Mutex;
use wayland_server::{
    protocol::{wl_pointer, wl_surface::WlSurface},
    Client, DataInit, Dispatch, DisplayHandle, Resource,
};

/// The latest enter serial for this pointer, invalidated on focus loss.
pub type PointerData = Mutex<Option<u32>>;
pub struct Cursor {
    pub surface: WlSurface,
    pub hotspot: (i32, i32),
}

impl State {
    pub fn hide_cursor(&mut self) {
        self.output_dirty |= self.cursor.take().is_some();
    }

    pub fn move_cursor(&mut self, x: f64, y: f64) {
        let position = (
            x.clamp(0.0, (self.width - 1).max(0) as f64) as i32,
            y.clamp(0.0, (self.height - 1).max(0) as f64) as i32,
        );
        if self.pointer_position != position {
            self.pointer_position = position;
            // This redraw uses the retained desktop image. A slow guest compositor
            // must not hold the pointer still until it submits another full frame.
            self.output_dirty |= self.cursor.is_some();
        }
    }

    pub fn cursor_layer(&self) -> Option<crate::scene::Layer> {
        let cursor = self.cursor.as_ref()?;
        if !cursor.surface.is_alive()
            || self.focus.as_ref()?.client()?.id() != cursor.surface.client()?.id()
        {
            return None;
        }
        let data = cursor.surface.data::<SurfaceData>()?.lock().unwrap();
        let (layout, bytes) = data.image.as_ref()?;
        Some(crate::scene::Layer {
            layout: layout.clone(),
            bytes: bytes.clone(),
            x: self.pointer_position.0.saturating_sub(cursor.hotspot.0),
            y: self.pointer_position.1.saturating_sub(cursor.hotspot.1),
        })
    }
}

impl Dispatch<wl_pointer::WlPointer, PointerData> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        pointer: &wl_pointer::WlPointer,
        request: wl_pointer::Request,
        enter: &PointerData,
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, pointer) {
            return;
        }
        if let wl_pointer::Request::SetCursor {
            serial,
            surface,
            hotspot_x,
            hotspot_y,
        } = request
        {
            if *enter.lock().unwrap() != Some(serial)
                || state
                    .focus
                    .as_ref()
                    .and_then(Resource::client)
                    .map(|c| c.id())
                    != Some(client.id())
            {
                return;
            }
            if let Some(surface) = surface {
                if surface.client().map(|c| c.id()) != Some(client.id()) {
                    return;
                }
                let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
                if data.xdg.is_some() || data.parent.is_some() {
                    pointer.post_error(wl_pointer::Error::Role, "surface already has another role");
                    return;
                }
                data.cursor_role = true;
                drop(data);
                state.cursor = Some(Cursor {
                    surface,
                    hotspot: (hotspot_x, hotspot_y),
                });
                state.output_dirty = true;
            } else {
                state.hide_cursor();
            }
        }
    }
}
