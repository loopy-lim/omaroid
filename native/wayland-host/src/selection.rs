use std::{
    fs::File,
    io::{self, Read},
    os::fd::{AsFd, AsRawFd, FromRawFd, OwnedFd},
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};
use wayland_server::{protocol::wl_data_source::WlDataSource, Resource};
pub const TEXT_LIMIT: usize = 64 * 1024;
pub const UTF8_MIMES: [&str; 3] = ["text/plain;charset=utf-8", "text/plain", "UTF8_STRING"];
const TIMEOUT: Duration = Duration::from_millis(500);
#[derive(Clone)]
pub enum Selection {
    Guest(WlDataSource),
    Android(Arc<String>),
}
impl Selection {
    pub fn mimes(&self) -> Vec<String> {
        match self {
            Self::Android(_) => UTF8_MIMES[..2].iter().map(|m| (*m).into()).collect(),
            Self::Guest(source) => source
                .data::<Mutex<Vec<String>>>()
                .unwrap()
                .lock()
                .unwrap()
                .iter()
                .filter(|m| UTF8_MIMES.contains(&m.as_str()))
                .cloned()
                .collect(),
        }
    }
    pub fn alive(&self) -> bool {
        match self {
            Self::Guest(source) => source.is_alive(),
            Self::Android(_) => true,
        }
    }
}
#[derive(Default)]
pub struct Content {
    pub(crate) text: String,
    pub(crate) revision: u64,
}
impl Content {
    pub fn text(&self) -> String {
        self.text.clone()
    }
    pub fn revision(&self) -> u64 {
        self.revision
    }
    pub(crate) fn update(&mut self, text: String) {
        if self.text != text {
            self.text = text;
            self.revision = self.revision.wrapping_add(1);
        }
    }
}
struct ReadTransfer {
    file: File,
    source: WlDataSource,
    bytes: Vec<u8>,
    started: Instant,
    destination: Option<OwnedFd>,
}
struct WriteTransfer {
    fd: OwnedFd,
    bytes: Arc<String>,
    offset: usize,
    started: Instant,
    source: Option<WlDataSource>,
}
pub struct Clipboard {
    pub store: Arc<Mutex<Content>>,
    reads: Vec<ReadTransfer>,
    writes: Vec<WriteTransfer>,
    started_jobs: usize,
    pub error: &'static str,
}
impl Default for Clipboard {
    fn default() -> Self {
        Self {
            store: Arc::new(Mutex::new(Content::default())),
            reads: vec![],
            writes: vec![],
            started_jobs: 0,
            error: "",
        }
    }
}
impl Clipboard {
    pub fn publish(&mut self, text: String) -> bool {
        if text.len() > TEXT_LIMIT {
            self.error = "text exceeds 64KiB";
            return false;
        }
        crate::safety::lock(&self.store).update(text);
        self.error = "";
        true
    }
    pub fn cancel_reads(&mut self) {
        self.reads.clear();
    }
    pub fn read_guest(&mut self, source: WlDataSource) -> io::Result<()> {
        let offered = source.data::<Mutex<Vec<String>>>().unwrap().lock().unwrap();
        let Some(mime) = UTF8_MIMES
            .iter()
            .find(|m| offered.iter().any(|s| s == **m))
            .map(|m| (*m).to_string())
        else {
            self.error = "unsupported selection MIME";
            return Ok(());
        };
        drop(offered);
        self.begin_read(source, mime, None)
    }
    pub fn relay_guest(
        &mut self,
        source: WlDataSource,
        mime: String,
        fd: OwnedFd,
    ) -> io::Result<()> {
        nonblocking(fd.as_raw_fd())?;
        self.begin_read(source, mime, Some(fd))
    }
    fn begin_read(
        &mut self,
        source: WlDataSource,
        mime: String,
        destination: Option<OwnedFd>,
    ) -> io::Result<()> {
        if self.reads.len() + self.writes.len() >= 8 || self.started_jobs >= 8 {
            self.error = "too many clipboard transfers";
            return Ok(());
        }
        let mut pair = [-1; 2];
        if unsafe { libc::pipe(pair.as_mut_ptr()) } != 0 {
            return Err(io::Error::last_os_error());
        }
        // Both ends immediately acquire RAII ownership; only the reader is nonblocking.
        let reader = unsafe { OwnedFd::from_raw_fd(pair[0]) };
        let writer = unsafe { OwnedFd::from_raw_fd(pair[1]) };
        for fd in [&reader, &writer] {
            if unsafe { libc::fcntl(fd.as_raw_fd(), libc::F_SETFD, libc::FD_CLOEXEC) } < 0 {
                return Err(io::Error::last_os_error());
            }
        }
        nonblocking(reader.as_raw_fd())?;
        source.send(mime, writer.as_fd());
        self.reads.push(ReadTransfer {
            file: File::from(reader),
            source,
            bytes: vec![],
            started: Instant::now(),
            destination,
        });
        self.started_jobs += 1;
        self.error = "";
        Ok(())
    }
    pub fn write_android(&mut self, fd: OwnedFd, text: Arc<String>) {
        if self.writes.len() + self.reads.len() >= 8 || self.started_jobs >= 8 {
            self.error = "too many clipboard transfers";
            return;
        }
        if nonblocking(fd.as_raw_fd()).is_err() {
            self.error = "clipboard write fd rejected";
            return;
        }
        self.writes.push(WriteTransfer {
            fd,
            bytes: text,
            offset: 0,
            started: Instant::now(),
            source: None,
        });
        self.started_jobs += 1;
    }
    pub fn tick(&mut self) {
        self.started_jobs = 0;
        let mut reads = std::mem::take(&mut self.reads);
        for mut transfer in reads.drain(..) {
            if !transfer.source.is_alive() {
                self.error = "selection source disconnected";
                continue;
            }
            if transfer.started.elapsed() >= TIMEOUT {
                self.error = "clipboard read timeout";
                continue;
            }
            let mut keep = false;
            let mut finished = false;
            let mut rejected = false;
            let mut buffer = [0; 4096];
            // Each job reads at most the text limit plus one byte in a worker tick.
            loop {
                let remaining = (TEXT_LIMIT + 1)
                    .saturating_sub(transfer.bytes.len())
                    .min(buffer.len());
                if remaining == 0 {
                    self.error = "text exceeds 64KiB";
                    rejected = true;
                    break;
                }
                match transfer.file.read(&mut buffer[..remaining]) {
                    Ok(0) => {
                        finished = true;
                        break;
                    }
                    Ok(count) => {
                        transfer.bytes.extend_from_slice(&buffer[..count]);
                        if transfer.bytes.len() > TEXT_LIMIT {
                            self.error = "text exceeds 64KiB";
                            rejected = true;
                            break;
                        }
                    }
                    Err(e) if e.kind() == io::ErrorKind::WouldBlock => {
                        keep = true;
                        break;
                    }
                    Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                    Err(_) => {
                        self.error = "clipboard read failed";
                        rejected = true;
                        break;
                    }
                }
            }
            if finished {
                match String::from_utf8(transfer.bytes) {
                    Ok(text) => {
                        if let Some(fd) = transfer.destination {
                            self.writes.push(WriteTransfer {
                                fd,
                                bytes: Arc::new(text),
                                offset: 0,
                                started: transfer.started,
                                source: Some(transfer.source),
                            });
                        } else {
                            self.publish(text);
                        }
                    }
                    Err(_) => self.error = "selection is not UTF-8",
                }
            } else if keep && !rejected {
                self.reads.push(transfer)
            }
        }
        let mut writes = std::mem::take(&mut self.writes);
        for mut transfer in writes.drain(..) {
            if transfer
                .source
                .as_ref()
                .is_some_and(|source| !source.is_alive())
            {
                self.error = "selection source disconnected";
                continue;
            }
            if transfer.started.elapsed() >= TIMEOUT {
                self.error = "clipboard write timeout";
                continue;
            }
            let bytes = &transfer.bytes.as_bytes()[transfer.offset..];
            if bytes.is_empty() {
                continue;
            }
            match write_without_sigpipe(transfer.fd.as_raw_fd(), bytes) {
                Ok(count) => {
                    transfer.offset += count;
                    if transfer.offset < transfer.bytes.len() {
                        self.writes.push(transfer)
                    }
                }
                Err(e)
                    if e.kind() == io::ErrorKind::WouldBlock
                        || e.kind() == io::ErrorKind::Interrupted =>
                {
                    self.writes.push(transfer)
                }
                Err(_) => self.error = "clipboard write failed",
            }
        }
    }
}
fn nonblocking(fd: i32) -> io::Result<()> {
    let mut info: libc::stat = unsafe { std::mem::zeroed() };
    if unsafe { libc::fstat(fd, &mut info) } < 0 {
        return Err(io::Error::last_os_error());
    }
    // O_NONBLOCK does not bound writes to regular files or devices. Clipboard uses pipes/sockets.
    if !matches!(info.st_mode & libc::S_IFMT, libc::S_IFIFO | libc::S_IFSOCK) {
        return Err(io::Error::new(
            io::ErrorKind::InvalidInput,
            "clipboard FD is not a pipe or socket",
        ));
    }
    let flags = unsafe { libc::fcntl(fd, libc::F_GETFL) };
    if flags < 0
        || unsafe { libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK) } < 0
        || unsafe { libc::fcntl(fd, libc::F_SETFD, libc::FD_CLOEXEC) } < 0
    {
        Err(io::Error::last_os_error())
    } else {
        Ok(())
    }
}
// JNI does not run Rust's process-wide SIGPIPE initialization. Block/consume only
// this thread's newly generated SIGPIPE, preserving the caller's signal mask.
fn write_without_sigpipe(fd: i32, bytes: &[u8]) -> io::Result<usize> {
    unsafe {
        let mut set: libc::sigset_t = std::mem::zeroed();
        let mut old: libc::sigset_t = std::mem::zeroed();
        let mut pending: libc::sigset_t = std::mem::zeroed();
        libc::sigemptyset(&mut set);
        libc::sigaddset(&mut set, libc::SIGPIPE);
        let error = libc::pthread_sigmask(libc::SIG_BLOCK, &set, &mut old);
        if error != 0 {
            return Err(io::Error::from_raw_os_error(error));
        }
        libc::sigpending(&mut pending);
        let was_pending = libc::sigismember(&pending, libc::SIGPIPE) == 1;
        let count = libc::write(fd, bytes.as_ptr().cast(), bytes.len());
        let error = io::Error::last_os_error();
        if count < 0 && error.raw_os_error() == Some(libc::EPIPE) && !was_pending {
            libc::sigpending(&mut pending);
            if libc::sigismember(&pending, libc::SIGPIPE) == 1 {
                let mut signal = 0;
                libc::sigwait(&set, &mut signal);
            }
        }
        libc::pthread_sigmask(libc::SIG_SETMASK, &old, std::ptr::null_mut());
        if count < 0 {
            Err(error)
        } else {
            Ok(count as usize)
        }
    }
}
pub fn text_from_utf16(units: &[u16]) -> Option<String> {
    if units.len() > TEXT_LIMIT {
        return None;
    }
    let text = String::from_utf16_lossy(units);
    (text.len() <= TEXT_LIMIT).then_some(text)
}
