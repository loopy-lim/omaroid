use loopy_wayland::{
    pixels::Layout,
    server::{Host, Target},
};
use std::{
    fs::OpenOptions,
    io::{Read, Write},
    os::fd::AsRawFd,
    os::unix::net::UnixStream,
    time::{Duration, Instant},
};
fn send_fd(stream: &UnixStream, id: u32, body: &[u32], fd: i32) {
    let mut data = words(&[id, (((body.len() * 4 + 8) as u32) << 16)]);
    data.extend(words(body));
    unsafe {
        let mut iov = libc::iovec {
            iov_base: data.as_mut_ptr().cast(),
            iov_len: data.len(),
        };
        let mut control = [0usize; 8];
        let mut hdr: libc::msghdr = std::mem::zeroed();
        hdr.msg_iov = &mut iov;
        hdr.msg_iovlen = 1;
        hdr.msg_control = control.as_mut_ptr().cast();
        hdr.msg_controllen = libc::CMSG_SPACE(4) as _;
        let c = libc::CMSG_FIRSTHDR(&hdr);
        (*c).cmsg_level = libc::SOL_SOCKET;
        (*c).cmsg_type = libc::SCM_RIGHTS;
        (*c).cmsg_len = libc::CMSG_LEN(4) as _;
        *(libc::CMSG_DATA(c).cast::<i32>()) = fd;
        assert_eq!(
            libc::sendmsg(stream.as_raw_fd(), &hdr, 0),
            data.len() as isize
        );
    }
}

struct Memory;
impl Target for Memory {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        Ok(())
    }
}
fn send(stream: &mut UnixStream, id: u32, op: u16, body: &[u8]) {
    stream.write_all(&id.to_ne_bytes()).unwrap();
    stream
        .write_all(&((((body.len() + 8) as u32) << 16) | u32::from(op)).to_ne_bytes())
        .unwrap();
    stream.write_all(body).unwrap();
}
fn words(values: &[u32]) -> Vec<u8> {
    values.iter().flat_map(|v| v.to_ne_bytes()).collect()
}
fn compositor(client: &mut UnixStream) {
    send(client, 1, 1, &words(&[2]));
    let mut bind = words(&[1, 14]);
    bind.extend(b"wl_compositor\0\0\0");
    bind.extend(words(&[4, 3]));
    send(client, 2, 0, &bind);
}
#[test]
fn rejecting_a_created_resource_disconnects_instead_of_panicking() {
    let path =
        std::env::temp_dir().join(format!("loopy-resource-limit-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut client = UnixStream::connect(&path).unwrap();
    compositor(&mut client);
    for id in 4..69 {
        send(&mut client, 3, 0, &words(&[id]));
    }
    host.tick().unwrap();
    assert!(
        host.client_error().contains("surface limit"),
        "{}",
        host.client_error()
    );
}
#[test]
fn regions_share_a_finite_object_budget() {
    let path = std::env::temp_dir().join(format!("loopy-object-limit-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut client = UnixStream::connect(&path).unwrap();
    compositor(&mut client);
    for id in 4..604 {
        send(&mut client, 3, 1, &words(&[id]));
    }
    host.tick().unwrap();
    assert!(
        host.client_error().contains("object limit"),
        "{}",
        host.client_error()
    );
}
#[test]
fn connections_share_a_finite_client_budget() {
    let path = std::env::temp_dir().join(format!("loopy-client-limit-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut clients = vec![];
    for _ in 0..9 {
        clients.push(UnixStream::connect(&path).unwrap());
        host.tick().unwrap();
    }
    assert!(
        host.client_error().contains("client limit"),
        "{}",
        host.client_error()
    );
}
#[test]
fn built_in_registry_objects_are_also_bounded() {
    let path =
        std::env::temp_dir().join(format!("loopy-registry-limit-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut client = UnixStream::connect(&path).unwrap();
    for id in 2..602 {
        send(&mut client, 1, 1, &words(&[id]));
        if id % 25 == 0 {
            host.tick().unwrap();
            if !host.client_error().is_empty() {
                break;
            }
            client.set_nonblocking(true).unwrap();
            let mut bytes = [0u8; 4096];
            while client.read(&mut bytes).is_ok_and(|n| n > 0) {}
            client.set_nonblocking(false).unwrap();
        }
    }
    host.tick().unwrap();
    assert!(
        host.client_error().contains("object limit"),
        "{}",
        host.client_error()
    );
}
#[test]
fn shm_fds_stay_bounded_even_after_pool_objects_are_destroyed() {
    let path = std::env::temp_dir().join(format!("loopy-fd-limit-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut client = UnixStream::connect(&path).unwrap();
    compositor(&mut client);
    let mut bind = words(&[2, 7]);
    bind.extend(b"wl_shm\0\0");
    bind.extend(words(&[1, 4]));
    send(&mut client, 2, 0, &bind);
    let fpath = path.with_extension("pixels");
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&fpath)
        .unwrap();
    std::fs::remove_file(fpath).unwrap();
    file.set_len(4).unwrap();
    for index in 0..32 {
        let id = 5 + index * 2;
        send_fd(&client, 4, &[id, 4], file.as_raw_fd());
        send(&mut client, id, 0, &words(&[id + 1, 0, 1, 1, 4, 0]));
        send(&mut client, id, 1, &[]);
    }
    send_fd(&client, 4, &[69, 4], file.as_raw_fd());
    host.tick().unwrap();
    assert!(
        host.client_error().contains("shm FD limit"),
        "{}",
        host.client_error()
    );
}
#[test]
fn protocol_disconnect_is_available_to_android_diagnostics() {
    let path = std::env::temp_dir().join(format!("loopy-disconnect-{}.sock", std::process::id()));
    let mut host = Host::new(&path, Box::new(Memory)).unwrap();
    let mut client = UnixStream::connect(&path).unwrap();
    send(&mut client, 1, 1, &words(&[2]));
    let mut bind = words(&[1, 14]); // First global is wl_compositor; string includes NUL.
    bind.extend(b"wl_compositor\0\0\0");
    bind.extend(words(&[4, 3]));
    send(&mut client, 2, 0, &bind);
    send(&mut client, 3, 0, &words(&[4]));
    send(&mut client, 4, 1, &words(&[0, 1, 0]));
    let deadline = Instant::now() + Duration::from_secs(1);
    while Instant::now() < deadline && !host.client_error().contains("nonzero buffer offset") {
        host.tick().unwrap();
    }
    assert!(
        host.client_error().contains("nonzero buffer offset"),
        "{}",
        host.client_error()
    );
}
