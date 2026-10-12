use crate::state::{State, SurfaceData};
use wayland_server::{
    protocol::{wl_subcompositor, wl_subsurface, wl_surface::WlSurface},
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource,
};
impl GlobalDispatch<wl_subcompositor::WlSubcompositor, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_subcompositor::WlSubcompositor>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let resource = init.init(new, ());
        if !state.allow_request(client, handle, &resource) {
            return;
        }
    }
}
impl Dispatch<wl_subcompositor::WlSubcompositor, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        compositor: &wl_subcompositor::WlSubcompositor,
        request: wl_subcompositor::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, compositor) {
            return;
        }
        if let wl_subcompositor::Request::GetSubsurface {
            id,
            surface,
            parent,
        } = request
        {
            if surface == parent {
                compositor.post_error(
                    wl_subcompositor::Error::BadSurface as u32,
                    "surface cannot parent itself",
                );
                return;
            }
            let mut ancestor = Some(parent.clone());
            let mut depth = 0;
            while let Some(p) = ancestor {
                if p == surface || depth >= 16 {
                    compositor.post_error(
                        wl_subcompositor::Error::BadSurface as u32,
                        "subsurface cycle or depth limit",
                    );
                    return;
                }
                ancestor = p
                    .data::<SurfaceData>()
                    .unwrap()
                    .lock()
                    .unwrap()
                    .parent
                    .clone();
                depth += 1;
            }
            let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
            if data.xdg.is_some() || data.parent.is_some() || data.cursor_role {
                compositor.post_error(
                    wl_subcompositor::Error::BadSurface as u32,
                    "surface already has a role",
                );
                return;
            }
            data.parent = Some(parent);
            data.synced = true;
            init.init(id, surface.clone());
        }
    }
}
impl Dispatch<wl_subsurface::WlSubsurface, WlSurface> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        sub: &wl_subsurface::WlSubsurface,
        request: wl_subsurface::Request,
        surface: &WlSurface,
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, sub) {
            return;
        }
        let below = matches!(request, wl_subsurface::Request::PlaceBelow { .. });
        let mut data = surface.data::<SurfaceData>().unwrap().lock().unwrap();
        match request {
            wl_subsurface::Request::SetPosition { x, y } => data.pending_position = Some((x, y)),
            wl_subsurface::Request::SetSync => data.synced = true,
            wl_subsurface::Request::SetDesync => {
                data.synced = false;
                data.ready = true;
            }
            wl_subsurface::Request::PlaceAbove { sibling }
            | wl_subsurface::Request::PlaceBelow { sibling } => {
                if sibling == *surface {
                    sub.post_error(
                        wl_subsurface::Error::BadSurface,
                        "surface is not its own sibling",
                    );
                    return;
                }
                let is_parent = Some(&sibling) == data.parent.as_ref();
                if !is_parent
                    && sibling
                        .data::<SurfaceData>()
                        .unwrap()
                        .lock()
                        .unwrap()
                        .parent
                        != data.parent
                {
                    sub.post_error(wl_subsurface::Error::BadSurface, "not a sibling");
                    return;
                }
                data.below_parent = if is_parent {
                    below
                } else {
                    sibling
                        .data::<SurfaceData>()
                        .unwrap()
                        .lock()
                        .unwrap()
                        .below_parent
                };
                state.output_dirty = true;
                if let Some(index) = state.surfaces.iter().position(|s| s == surface) {
                    let value = state.surfaces.remove(index);
                    if let Some(position) = state.surfaces.iter().position(|s| s == &sibling) {
                        state.surfaces.insert(
                            (position + if below { 0 } else { 1 }).min(state.surfaces.len()),
                            value,
                        );
                    } else {
                        state.surfaces.push(value);
                    }
                }
            }
            _ => {}
        }
    }
}
