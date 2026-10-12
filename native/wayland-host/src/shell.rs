use crate::state::{State, SurfaceData};
use wayland_protocols::xdg::shell::server::{
    xdg_positioner, xdg_surface, xdg_toplevel, xdg_wm_base,
};
use wayland_server::{
    protocol::wl_surface::WlSurface, Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch,
    New, Resource,
};
impl GlobalDispatch<xdg_wm_base::XdgWmBase, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<xdg_wm_base::XdgWmBase>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let resource = init.init(new, ());
        if !state.allow_request(client, handle, &resource) {
            return;
        }
    }
}
impl Dispatch<xdg_wm_base::XdgWmBase, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        base: &xdg_wm_base::XdgWmBase,
        request: xdg_wm_base::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, base) {
            return;
        }
        match request {
            xdg_wm_base::Request::CreatePositioner { id } => {
                init.init(id, ());
            }
            xdg_wm_base::Request::GetXdgSurface { id, surface } => {
                let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
                if data.xdg.is_some() || data.parent.is_some() || data.cursor_role {
                    base.post_error(
                        xdg_wm_base::Error::Role as u32,
                        "surface already has an xdg role",
                    );
                    return;
                }
                let xdg = init.init(id, surface.clone());
                data.xdg = Some(xdg);
            }
            xdg_wm_base::Request::Destroy => {
                let _ = base;
            }
            _ => {}
        }
    }
}
impl Dispatch<xdg_surface::XdgSurface, WlSurface> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        xdg: &xdg_surface::XdgSurface,
        request: xdg_surface::Request,
        surface: &WlSurface,
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, xdg) {
            return;
        }
        let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
        match request {
            xdg_surface::Request::GetToplevel { id } => {
                if data.top.is_some() {
                    xdg.post_error(
                        xdg_surface::Error::AlreadyConstructed as u32,
                        "toplevel already constructed",
                    );
                    return;
                }
                data.top = Some(init.init(id, surface.clone()));
            }
            xdg_surface::Request::AckConfigure { serial } => {
                if let Some(index) = data.configures.iter().position(|sent| *sent == serial) {
                    data.configures.drain(..=index);
                    data.acked = true
                } else {
                    xdg.post_error(
                        xdg_surface::Error::InvalidSerial,
                        "unknown configure serial",
                    );
                }
            }
            xdg_surface::Request::GetPopup { .. } => {
                xdg.post_error(
                    xdg_surface::Error::NotConstructed as u32,
                    "popup windows unsupported by single-window host",
                );
            }
            xdg_surface::Request::SetWindowGeometry { width, height, .. } => {
                if width <= 0 || height <= 0 {
                    xdg.post_error(xdg_surface::Error::InvalidSize, "invalid window geometry");
                }
            }
            _ => {}
        }
    }
}
impl Dispatch<xdg_toplevel::XdgToplevel, WlSurface> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        top: &xdg_toplevel::XdgToplevel,
        request: xdg_toplevel::Request,
        surface: &WlSurface,
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, top) {
            return;
        }
        match request {
            xdg_toplevel::Request::SetFullscreen { .. }
            | xdg_toplevel::Request::UnsetFullscreen
            | xdg_toplevel::Request::SetMaximized
            | xdg_toplevel::Request::UnsetMaximized => {
                let data = surface.data::<SurfaceData>().unwrap();
                let mut data = data.lock().unwrap();
                if data.serial.is_some() {
                    state.configure(&mut data);
                }
            }
            _ => {}
        }
    }
}
impl Dispatch<xdg_positioner::XdgPositioner, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &xdg_positioner::XdgPositioner,
        _: xdg_positioner::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}
