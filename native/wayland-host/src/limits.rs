use wayland_server::{
    backend::{protocol::ProtocolError, DisconnectReason},
    Client, DisplayHandle, Resource,
};

pub const CLIENTS: usize = 8;
pub const OBJECTS_PER_CLIENT: usize = 512;
pub const OBJECTS_TOTAL: usize = 1024;
pub const SHM_FDS: usize = 32;
pub const INPUT_OBJECTS: usize = 16;

pub fn allow(client: &Client, handle: &DisplayHandle, creator: &impl Resource) -> bool {
    let backend = handle.backend_handle();
    let mut own = 0;
    let _ = backend.with_all_objects_for(client.id(), |_| own += 1);
    let mut clients = vec![];
    backend.with_all_clients(|id| clients.push(id));
    let mut total = 0;
    for id in clients {
        let _ = backend.with_all_objects_for(id, |_| total += 1);
    }
    if own > OBJECTS_PER_CLIENT || total > OBJECTS_TOTAL {
        creator.post_error(0u32, "Wayland object limit");
        false
    } else {
        true
    }
}
pub fn enforce(handle: &DisplayHandle) {
    let backend = handle.backend_handle();
    let mut clients = vec![];
    backend.with_all_clients(|id| clients.push(id));
    let mut total = 0;
    for id in &clients {
        let mut own = 0;
        let _ = backend.with_all_objects_for(id.clone(), |_| own += 1);
        total += own;
        if own > OBJECTS_PER_CLIENT {
            backend.kill_client(id.clone(), limit_error());
        }
    }
    if total > OBJECTS_TOTAL {
        if let Some(client) = clients.last() {
            backend.kill_client(client.clone(), limit_error());
        }
    }
}
fn limit_error() -> DisconnectReason {
    DisconnectReason::ProtocolError(ProtocolError {
        code: 1,
        object_id: 1,
        object_interface: "wl_display".into(),
        message: "Wayland object limit".into(),
    })
}
