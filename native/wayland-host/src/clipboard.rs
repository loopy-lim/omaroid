use crate::{
    selection::{Selection, UTF8_MIMES},
    state::State,
};
use std::sync::{Arc, Mutex};
use wayland_server::{
    protocol::{wl_data_device, wl_data_device_manager, wl_data_offer, wl_data_source},
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource,
};
impl State {
    pub fn send_selection(&mut self, handle: &DisplayHandle) {
        for device in &self.devices {
            if !device.is_alive() {
                continue;
            }
            let Some(client) = device.client() else {
                continue;
            };
            if self
                .focus
                .as_ref()
                .and_then(Resource::client)
                .map(|c| c.id())
                != Some(client.id())
            {
                device.selection(None);
                continue;
            }
            if let Some(selection) = self.selection.clone().filter(Selection::alive) {
                if let Ok(offer) = client
                    .create_resource::<wl_data_offer::WlDataOffer, Selection, State>(
                        handle,
                        device.version().min(3),
                        selection.clone(),
                    )
                {
                    device.data_offer(&offer);
                    for mime in selection.mimes() {
                        offer.offer(mime);
                    }
                    device.selection(Some(&offer));
                }
            } else {
                device.selection(None);
            }
        }
    }
    pub fn android_clipboard(&mut self, text: String, handle: &DisplayHandle) {
        if !self.clipboard.publish(text.clone()) {
            return;
        }
        self.clipboard.cancel_reads();
        if let Some(Selection::Guest(old)) = self.selection.take() {
            if old.is_alive() {
                old.cancelled();
            }
        }
        self.selection = Some(Selection::Android(Arc::new(text)));
        self.send_selection(handle);
    }
}
impl GlobalDispatch<wl_data_device_manager::WlDataDeviceManager, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_data_device_manager::WlDataDeviceManager>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let resource = init.init(new, ());
        if !state.allow_request(client, handle, &resource) {
            return;
        }
    }
}
impl Dispatch<wl_data_device_manager::WlDataDeviceManager, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        manager: &wl_data_device_manager::WlDataDeviceManager,
        request: wl_data_device_manager::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, manager) {
            return;
        }
        match request {
            wl_data_device_manager::Request::CreateDataSource { id } => {
                init.init(id, Mutex::new(Vec::<String>::new()));
            }
            wl_data_device_manager::Request::GetDataDevice { id, .. } => {
                state.devices.retain(Resource::is_alive);
                if state.devices.len() >= crate::limits::INPUT_OBJECTS {
                    manager.post_error(0u32, "data device object limit");
                    return;
                }
                state.devices.push(init.init(id, ()));
                state.send_selection(handle);
            }
            _ => {}
        }
    }
}
impl Dispatch<wl_data_source::WlDataSource, Mutex<Vec<String>>> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        source: &wl_data_source::WlDataSource,
        request: wl_data_source::Request,
        mimes: &Mutex<Vec<String>>,
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, source) {
            return;
        }
        if let wl_data_source::Request::Offer { mime_type } = request {
            let mut mimes = mimes.lock().unwrap();
            if mime_type.len() > 256 || mimes.len() >= 32 {
                source.post_error(0u32, "clipboard MIME limit");
                return;
            }
            if !mimes.contains(&mime_type) {
                mimes.push(mime_type)
            }
        }
    }
}
impl Dispatch<wl_data_device::WlDataDevice, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        device: &wl_data_device::WlDataDevice,
        request: wl_data_device::Request,
        _: &(),
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, device) {
            return;
        }
        match request {
            wl_data_device::Request::SetSelection { source, serial } => {
                if state
                    .focus
                    .as_ref()
                    .and_then(Resource::client)
                    .map(|c| c.id())
                    != Some(client.id())
                {
                    return;
                }
                if !state
                    .input_serials
                    .iter()
                    .any(|(id, sent)| *id == client.id() && *sent == serial)
                    || source
                        .as_ref()
                        .is_some_and(|source| source.client().map(|c| c.id()) != Some(client.id()))
                {
                    return;
                }
                state.clipboard.cancel_reads();
                if let Some(Selection::Guest(old)) = state.selection.take() {
                    if Some(&old) != source.as_ref() && old.is_alive() {
                        old.cancelled();
                    }
                }
                state.selection = source.clone().map(Selection::Guest);
                state.send_selection(handle);
                if let Some(source) = source {
                    if state.clipboard.read_guest(source).is_err() {
                        state.clipboard.error = "clipboard pipe creation failed";
                    }
                } else {
                    state.clipboard.publish(String::new());
                }
            }
            wl_data_device::Request::StartDrag { .. } => {
                device.post_error(0u32, "drag and drop unsupported")
            }
            _ => {}
        }
    }
}
impl Dispatch<wl_data_offer::WlDataOffer, Selection> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        offer: &wl_data_offer::WlDataOffer,
        request: wl_data_offer::Request,
        selection: &Selection,
        handle: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, offer) {
            return;
        }
        match request {
            wl_data_offer::Request::Accept { mime_type, .. } => {
                if let Selection::Guest(source) = selection {
                    if source.is_alive() {
                        source.target(mime_type);
                    }
                }
            }
            wl_data_offer::Request::Receive { mime_type, fd } => {
                if !UTF8_MIMES.contains(&mime_type.as_str()) {
                    return;
                }
                match selection {
                    Selection::Guest(source) => {
                        if source.is_alive() && selection.mimes().contains(&mime_type) {
                            if state
                                .clipboard
                                .relay_guest(source.clone(), mime_type, fd)
                                .is_err()
                            {
                                state.clipboard.error = "clipboard relay fd rejected";
                            }
                        }
                    }
                    Selection::Android(text) => state.clipboard.write_android(fd, text.clone()),
                }
            }
            _ => {}
        }
    }
}
