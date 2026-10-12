pub use loopy_wayland::{
    pixels::Layout,
    server::{Host, Target},
};
pub use std::{
    collections::HashMap,
    fs::OpenOptions,
    io::{Read, Write},
    os::{
        fd::{AsRawFd, FromRawFd},
        unix::fs::FileExt,
        unix::net::UnixStream,
    },
    path::Path,
    sync::{
        atomic::{AtomicBool, Ordering},
        mpsc, Arc, Mutex,
    },
    thread,
    time::{Duration, Instant},
};
pub struct Memory(pub Arc<Mutex<Vec<u8>>>);
impl Target for Memory {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, l: &Layout, data: &[u8]) -> std::io::Result<()> {
        l.copy_rgba(data, &mut self.0.lock().unwrap(), 2, 1, 8)
            .map_err(|e| std::io::Error::other(format!("{e:?}")))
    }
}
pub fn words(words: &[u32]) -> Vec<u8> {
    words.iter().flat_map(|w| w.to_ne_bytes()).collect()
}
pub fn string(s: &str) -> Vec<u8> {
    let mut b = words(&[(s.len() + 1) as u32]);
    b.extend(s.bytes());
    b.push(0);
    while b.len() % 4 != 0 {
        b.push(0);
    }
    b
}
pub fn request(stream: &mut UnixStream, id: u32, op: u16, body: &[u8]) {
    stream
        .write_all(&words(&[id, (((body.len() + 8) as u32) << 16) | op as u32]))
        .unwrap();
    stream.write_all(body).unwrap();
}
pub fn message(stream: &mut UnixStream) -> (u32, u16, Vec<u8>) {
    let mut header = [0; 8];
    stream.read_exact(&mut header).unwrap();
    let id = u32::from_ne_bytes(header[0..4].try_into().unwrap());
    let h = u32::from_ne_bytes(header[4..8].try_into().unwrap());
    let mut b = vec![0; (h >> 16) as usize - 8];
    stream.read_exact(&mut b).unwrap();
    (id, h as u16, b)
}
pub fn word(b: &[u8], i: usize) -> u32 {
    u32::from_ne_bytes(b[i * 4..i * 4 + 4].try_into().unwrap())
}
pub fn bind(
    stream: &mut UnixStream,
    globals: &HashMap<String, u32>,
    interface: &str,
    id: u32,
    version: u32,
) {
    let mut b = words(&[globals[interface]]);
    b.extend(string(interface));
    b.extend(words(&[version, id]));
    request(stream, 2, 0, &b);
}
pub fn send_fd(stream: &UnixStream, id: u32, op: u16, body: &[u8], fd: i32) {
    let mut data = words(&[id, (((body.len() + 8) as u32) << 16) | op as u32]);
    data.extend(body);
    unsafe {
        let mut iov = libc::iovec {
            iov_base: data.as_mut_ptr().cast(),
            iov_len: data.len(),
        };
        let size = libc::CMSG_SPACE(std::mem::size_of::<i32>() as u32) as usize;
        let mut control = vec![0usize; size.div_ceil(std::mem::size_of::<usize>())];
        let mut hdr: libc::msghdr = std::mem::zeroed();
        hdr.msg_iov = &mut iov;
        hdr.msg_iovlen = 1;
        hdr.msg_control = control.as_mut_ptr().cast();
        hdr.msg_controllen = size as _;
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
pub fn message_fd(stream: &mut UnixStream) -> (u32, u16, Vec<u8>, Option<std::fs::File>) {
    let mut header = [0u8; 8];
    let mut control = [0usize; 16];
    let mut file = None;
    let count = unsafe {
        let mut iov = libc::iovec {
            iov_base: header.as_mut_ptr().cast(),
            iov_len: 8,
        };
        let mut hdr: libc::msghdr = std::mem::zeroed();
        hdr.msg_iov = &mut iov;
        hdr.msg_iovlen = 1;
        hdr.msg_control = control.as_mut_ptr().cast();
        hdr.msg_controllen = std::mem::size_of_val(&control) as _;
        let count = libc::recvmsg(stream.as_raw_fd(), &mut hdr, 0);
        assert!(count > 0);
        let c = libc::CMSG_FIRSTHDR(&hdr);
        if !c.is_null() && (*c).cmsg_level == libc::SOL_SOCKET && (*c).cmsg_type == libc::SCM_RIGHTS
        {
            file = Some(std::fs::File::from_raw_fd(
                *(libc::CMSG_DATA(c).cast::<i32>()),
            ));
        }
        count as usize
    };
    if count < 8 {
        stream.read_exact(&mut header[count..]).unwrap();
    }
    let id = u32::from_ne_bytes(header[0..4].try_into().unwrap());
    let h = u32::from_ne_bytes(header[4..8].try_into().unwrap());
    let mut b = vec![0; (h >> 16) as usize - 8];
    stream.read_exact(&mut b).unwrap();
    (id, h as u16, b, file)
}
