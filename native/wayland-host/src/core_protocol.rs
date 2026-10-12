use crate::{
    pixels::Layout,
    shm::{Buffer, Pool},
    state::{State, Surface, SurfaceData},
};
use std::{
    fs::File,
    sync::{Arc, Mutex},
};
use wayland_server::{
    protocol::{
        wl_buffer, wl_callback, wl_compositor, wl_output, wl_region, wl_shm, wl_shm_pool,
        wl_surface,
    },
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource,
};
impl GlobalDispatch<wl_compositor::WlCompositor, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_compositor::WlCompositor>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let resource = init.init(new, ());
        if !state.allow_request(client, handle, &resource) {
            return;
        }
    }
}
impl Dispatch<wl_compositor::WlCompositor, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        compositor: &wl_compositor::WlCompositor,
        request: wl_compositor::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, compositor) {
            return;
        }
        match request {
            wl_compositor::Request::CreateSurface { id } => {
                if state.surfaces.len() >= 64 {
                    compositor.post_error(0u32, "surface limit");
                    return;
                }
                let surface = init.init(id, Arc::new(Mutex::new(Surface::default())));
                state.surfaces.push(surface);
            }
            wl_compositor::Request::CreateRegion { id } => {
                init.init(id, ());
            }
            _ => {}
        }
    }
}
impl Dispatch<wl_surface::WlSurface, SurfaceData> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        surface: &wl_surface::WlSurface,
        request: wl_surface::Request,
        data: &SurfaceData,
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, surface) {
            return;
        }
        let mut data = data.lock().unwrap();
        match request {
            wl_surface::Request::Attach { buffer, x, y } => {
                if x != 0 || y != 0 {
                    surface.post_error(0u32, "nonzero buffer offset unsupported");
                    return;
                }
                data.pending = Some(buffer);
            }
            wl_surface::Request::Frame { callback } => {
                if data.waiting.len() + data.callbacks.len() >= 64 {
                    surface.post_error(0u32, "frame callback limit");
                    return;
                }
                data.waiting.push(init.init(callback, ()));
            }
            wl_surface::Request::SetBufferScale { scale } => {
                if scale != 1 {
                    surface.post_error(wl_surface::Error::InvalidScale, "only scale 1 supported");
                }
            }
            wl_surface::Request::SetBufferTransform { transform } => {
                if !matches!(
                    transform,
                    wayland_server::WEnum::Value(wl_output::Transform::Normal)
                ) {
                    surface.post_error(
                        wl_surface::Error::InvalidTransform,
                        "only normal transform supported",
                    );
                }
            }
            wl_surface::Request::Commit => {
                state.commits += 1;
                let mut unmapping = false;
                if let Some(pending) = data.pending.take() {
                    if pending.is_some() && data.xdg.is_some() && !data.acked {
                        data.xdg.as_ref().unwrap().post_error(wayland_protocols::xdg::shell::server::xdg_surface::Error::UnconfiguredBuffer,"buffer before configure acknowledgement");
                        return;
                    }
                    unmapping = pending.is_none() && data.top.is_some() && data.serial.is_some();
                    if let Some(old) = data.current.take() {
                        if data.busy && old.is_alive() {
                            old.release();
                        }
                    }
                    data.busy = pending.is_some();
                    data.current = pending;
                }
                if unmapping {
                    data.serial = None;
                    data.configures.clear();
                    data.acked = false;
                }
                // An unmap resets xdg state. Send the next configure only after the
                // client's new bufferless initial commit (wlroots waits across a sync).
                if !unmapping && data.top.is_some() && data.serial.is_none() {
                    state.configure(&mut data);
                }
                data.dirty = true;
                data.ready = !data.synced;
                let waiting = std::mem::take(&mut data.waiting);
                data.callbacks.extend(waiting);
                let unmapped = data.current.is_none() && state.focus.as_ref() == Some(surface);
                drop(data);
                state.latch_children(surface);
                if unmapped {
                    state.clear_focus();
                }
            }
            _ => {}
        }
    }
    fn destroyed(
        state: &mut Self,
        _: wayland_server::backend::ClientId,
        surface: &wl_surface::WlSurface,
        data: &SurfaceData,
    ) {
        if state.focus.as_ref() == Some(surface) {
            state.clear_focus();
        }
        if state.cursor.as_ref().is_some_and(|c| c.surface == *surface) {
            state.hide_cursor();
        }
        // Role userdata contains WlSurface handles; clear reverse links before resource removal.
        *crate::safety::lock(data) = Surface::default();
    }
}
impl GlobalDispatch<wl_shm::WlShm, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_shm::WlShm>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let shm = init.init(new, ());
        if !state.allow_request(client, handle, &shm) {
            return;
        }
        shm.format(wl_shm::Format::Argb8888);
        shm.format(wl_shm::Format::Xrgb8888);
    }
}
impl Dispatch<wl_shm::WlShm, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        shm: &wl_shm::WlShm,
        request: wl_shm::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, shm) {
            return;
        }
        if let wl_shm::Request::CreatePool { id, fd, size } = request {
            state.pools.retain(|p| p.strong_count() > 0);
            if state.pools.len() >= crate::limits::SHM_FDS {
                shm.post_error(wl_shm::Error::InvalidFd, "shm FD limit");
                return;
            }
            match Pool::new(File::from(fd), size) {
                Ok(pool) => {
                    state.pools.push(Arc::downgrade(&pool));
                    init.init(id, pool);
                }
                Err(e) => shm.post_error(wl_shm::Error::InvalidFd, e.to_string()),
            }
        }
    }
}
impl Dispatch<wl_shm_pool::WlShmPool, Arc<Pool>> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        pool_resource: &wl_shm_pool::WlShmPool,
        request: wl_shm_pool::Request,
        pool: &Arc<Pool>,
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, pool_resource) {
            return;
        }
        match request {
            wl_shm_pool::Request::CreateBuffer {
                id,
                offset,
                width,
                height,
                stride,
                format,
            } => {
                let format: u32 = format.into();
                match Layout::checked(
                    offset,
                    width,
                    height,
                    stride,
                    format,
                    *pool.size.lock().unwrap(),
                ) {
                    Ok(layout) => {
                        if layout
                            .end()
                            .unwrap_or(usize::MAX)
                            .saturating_sub(layout.offset)
                            > crate::shm::MAX_FRAME
                        {
                            pool_resource.post_error(
                                wl_shm::Error::InvalidStride,
                                "buffer pixels exceed 64MiB",
                            );
                            return;
                        }
                        init.init(
                            id,
                            Arc::new(Buffer {
                                pool: pool.clone(),
                                layout,
                            }),
                        );
                    }
                    Err(e) => pool_resource.post_error(
                        wl_shm::Error::InvalidStride as u32,
                        format!("invalid shm buffer: {e:?}"),
                    ),
                }
            }
            wl_shm_pool::Request::Resize { size } => {
                if let Err(e) = pool.resize(size) {
                    pool_resource.post_error(wl_shm::Error::InvalidFd, e.to_string());
                }
            }
            _ => {}
        }
    }
}
macro_rules! empty_dispatch {
    ($interface:ty,$data:ty) => {
        impl Dispatch<$interface, $data> for State {
            fn request(
                _: &mut Self,
                _: &Client,
                _: &$interface,
                _: <$interface as Resource>::Request,
                _: &$data,
                _: &DisplayHandle,
                _: &mut DataInit<'_, Self>,
            ) {
            }
        }
    };
}
empty_dispatch!(wl_region::WlRegion, ());
empty_dispatch!(wl_callback::WlCallback, ());
empty_dispatch!(wl_buffer::WlBuffer, Arc<Buffer>);
impl GlobalDispatch<wl_output::WlOutput, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_output::WlOutput>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let output = init.init(new, ());
        if !state.allow_request(client, handle, &output) {
            return;
        }
        state.outputs.retain(Resource::is_alive);
        if state.outputs.len() >= crate::limits::INPUT_OBJECTS {
            output.post_error(0u32, "output object limit");
            return;
        }
        let (w, h) = (state.width, state.height);
        output.geometry(
            0,
            0,
            w / 4,
            h / 4,
            wl_output::Subpixel::Unknown,
            "Loopy".into(),
            "Android Surface".into(),
            wl_output::Transform::Normal,
        );
        output.mode(
            wl_output::Mode::Current | wl_output::Mode::Preferred,
            w,
            h,
            state.refresh_millihz as i32,
        );
        if output.version() >= 2 {
            output.scale(1);
            output.done();
        }
        state.outputs.push(output);
    }
}
empty_dispatch!(wl_output::WlOutput, ());
