#[allow(dead_code, unused_imports)]
mod common;
use common::*;
use loopy_wayland::{
    display_target::{DisplayControl, DisplayTarget},
    input_queue::{Event, Inbox},
};
use std::path::PathBuf;

// Real wire clients share one Host and one Android attachment for this fixture.
// Only the JNI worker's take_attached -> Host.tick boundary is controlled.
struct Rig {
    host: Host,
    path: PathBuf,
    output: DisplayControl,
    inbox: Arc<Inbox>,
}
impl Rig {
    fn new(name: &str) -> Self {
        Self::with_target(name, Box::new(Memory(Arc::new(Mutex::new(vec![0; 8])))))
    }
    fn with_target(name: &str, window: Box<dyn Target>) -> Self {
        let directory = std::env::temp_dir().join(format!("lci-{name}-{}", std::process::id()));
        std::fs::create_dir(&directory).unwrap();
        let path = directory.join("wayland.sock");
        let (target, output) = DisplayTarget::attached(window).unwrap();
        let inbox = Arc::new(Inbox::new(8));
        Self {
            host: Host::with_input_queue(&path, Box::new(target), inbox.clone()).unwrap(),
            path,
            output,
            inbox,
        }
    }
    fn drain(&mut self) {
        let batch = self.inbox.take_attached(|| self.output.token());
        if batch.reset {
            self.host.clear_input();
        }
        for event in batch.events {
            match event {
                Event::Key(key, down) => self.host.key(key, down),
                Event::Pointer(x, y, button, down, scroll) => {
                    self.host.pointer(x, y, button, down, scroll)
                }
                Event::Scroll(x, y, horizontal, vertical) => {
                    self.host.scroll(x, y, horizontal, vertical)
                }
            }
        }
    }
    fn offer_after_empty_drain(&mut self, event: Event) {
        self.drain();
        assert_eq!(self.inbox.metrics().1, 0);
        let (boundary_tx, boundary_rx) = mpsc::channel();
        let (admitted_tx, admitted_rx) = mpsc::channel();
        let pending = self.inbox.clone();
        let output = self.output.clone();
        let producer = thread::spawn(move || {
            boundary_rx.recv_timeout(Duration::from_secs(1)).unwrap();
            pending.push_attached(event, || output.token());
            admitted_tx.send(()).unwrap();
        });
        // The worker already drained, but has not dispatched Wayland requests.
        boundary_tx.send(()).unwrap();
        admitted_rx
            .recv_timeout(Duration::from_secs(1))
            .expect("input admission did not cross the controlled worker boundary");
        producer.join().unwrap();
        assert_eq!(self.inbox.metrics().1, 1);
    }
}
impl Drop for Rig {
    fn drop(&mut self) {
        std::fs::remove_dir_all(self.path.parent().unwrap()).unwrap();
    }
}

struct Client {
    stream: UnixStream,
    callback: u32,
}
impl Client {
    fn prepared(rig: &mut Rig) -> Self {
        let stream = UnixStream::connect(&rig.path).unwrap();
        stream
            .set_read_timeout(Some(Duration::from_secs(1)))
            .unwrap();
        let mut client = Self {
            stream,
            callback: 3,
        };
        client.send(1, 1, &[2]);
        let mut globals = HashMap::new();
        for (id, op, body) in client.events(&mut rig.host) {
            if id == 2 && op == 0 {
                let length = word(&body, 1) as usize;
                globals.insert(
                    String::from_utf8(body[8..8 + length - 1].to_vec()).unwrap(),
                    word(&body, 0),
                );
            }
        }
        for (interface, id, version) in [
            ("wl_compositor", 4, 4),
            ("wl_shm", 5, 1),
            ("xdg_wm_base", 6, 1),
            ("wl_seat", 7, 5),
        ] {
            bind(&mut client.stream, &globals, interface, id, version);
        }
        client.send(4, 0, &[8]);
        client.send(6, 2, &[9, 8]);
        client.send(9, 1, &[10]);
        client.send(7, 1, &[11]);
        client.send(8, 6, &[]);
        let configure = client
            .events(&mut rig.host)
            .iter()
            .find_map(|(id, op, body)| (*id == 9 && *op == 0).then(|| word(body, 0)))
            .expect("initial configure");
        client.send(9, 4, &[configure]);
        client
    }
    fn send(&mut self, id: u32, op: u16, body: &[u32]) {
        request(&mut self.stream, id, op, &words(body));
    }
    fn events(&mut self, host: &mut Host) -> Vec<(u32, u16, Vec<u8>)> {
        let callback = self.callback;
        self.send(1, 0, &[callback]);
        host.tick().unwrap();
        let mut events = vec![];
        loop {
            let (id, op, body, _) = message_fd(&mut self.stream);
            if id == callback {
                return events;
            }
            events.push((id, op, body));
        }
    }
    fn commit_pixels(&mut self) {
        let path = std::env::temp_dir().join(format!(
            "loopy-client-input-pixels-{}-{:?}",
            std::process::id(),
            thread::current().id()
        ));
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create_new(true)
            .open(&path)
            .unwrap();
        std::fs::remove_file(path).unwrap();
        file.set_len(8).unwrap();
        file.write_all_at(&[10, 20, 30, 255, 40, 50, 60, 255], 0)
            .unwrap();
        send_fd(&self.stream, 5, 0, &words(&[12, 8]), file.as_raw_fd());
        self.send(12, 0, &[13, 0, 2, 1, 8, 1]);
        self.send(12, 1, &[]);
        self.send(8, 1, &[13, 0, 0]);
        self.send(8, 6, &[]);
    }
    fn await_focus(&mut self, host: &mut Host) -> Vec<(u32, u16, Vec<u8>)> {
        // Make this commit render in exactly one tick: sync.done precedes the
        // render/focus events, so read those remaining events without ticking again.
        thread::sleep(host.frame_wait());
        let mut events = self.events(host);
        loop {
            if events.iter().any(|(id, op, _)| *id == 11 && *op == 1) {
                return events;
            }
            let (id, op, body, _) = message_fd(&mut self.stream);
            events.push((id, op, body));
        }
    }
}
fn keys(events: &[(u32, u16, Vec<u8>)]) -> Vec<(u32, u32)> {
    events
        .iter()
        .filter(|(id, op, _)| *id == 11 && *op == 3)
        .map(|(_, _, body)| (word(body, 2), word(body, 3)))
        .collect()
}

#[test]
fn queued_key_reaches_the_unchanged_focused_client() {
    let mut rig = Rig::new("same-client");
    let mut client = Client::prepared(&mut rig);
    client.commit_pixels();
    client.await_focus(&mut rig.host);
    rig.offer_after_empty_drain(Event::Key(30, true));
    rig.drain();
    assert_eq!(keys(&client.events(&mut rig.host)), [(30, 1)]);
}

#[test]
fn delivered_holds_are_cleared_when_the_focused_client_disconnects() {
    let mut rig = Rig::new("delivered-hold");
    let mut old = Client::prepared(&mut rig);
    old.commit_pixels();
    old.await_focus(&mut rig.host);
    rig.inbox
        .push_attached(Event::Key(29, true), || rig.output.token());
    rig.drain();
    assert_eq!(keys(&old.events(&mut rig.host)), [(29, 1)]);
    let mut successor = Client::prepared(&mut rig);
    let token = rig.output.token();
    drop(old);
    successor.commit_pixels();
    let entered = successor.await_focus(&mut rig.host);
    assert_eq!(rig.output.token(), token);
    assert!(entered.iter().any(|(id, op, body)| {
        *id == 11 && *op == 1 && word(body, 2) == 0 // Empty wl_keyboard.enter key array.
    }));
    rig.inbox
        .push_attached(Event::Key(30, true), || rig.output.token());
    rig.drain();
    let fresh = successor.events(&mut rig.host);
    assert_eq!(keys(&fresh), [(30, 1)]);
    assert!(fresh.iter().any(|(id, op, body)| {
        *id == 11 && *op == 4 && word(body, 1) == 0 // Retired Ctrl is no longer depressed.
    }));
}

#[test]
fn pending_old_client_key_cannot_replay_into_a_successor_on_the_same_attachment() {
    let mut rig = Rig::new("pending-old-key");
    let mut old = Client::prepared(&mut rig);
    old.commit_pixels();
    old.await_focus(&mut rig.host);
    let mut successor = Client::prepared(&mut rig); // Configured, but has no mapped pixels/focus.
    rig.host.key(31, true);
    rig.host.key(31, false);
    assert_eq!(keys(&old.events(&mut rig.host)), [(31, 1), (31, 0)]);
    let token = rig.output.token();
    rig.offer_after_empty_drain(Event::Key(30, true));
    drop(old); // Real socket teardown dispatches wl_surface::destroyed/clear_focus.
    successor.commit_pixels();
    let entered = successor.await_focus(&mut rig.host);
    assert_eq!(rig.output.token(), token, "Android Surface is unchanged");
    assert!(
        keys(&entered).is_empty(),
        "queued JNI key has not drained yet"
    );
    rig.drain(); // Next JNI worker iteration, after the new client received focus.
    let received = keys(&successor.events(&mut rig.host));
    assert!(
        received.is_empty(),
        "old-client pending key crossed a real disconnect/focus boundary: {received:?}"
    );
    rig.inbox
        .push_attached(Event::Key(32, true), || rig.output.token());
    rig.drain();
    assert_eq!(keys(&successor.events(&mut rig.host)), [(32, 1)]);
}

#[test]
fn background_client_disconnect_does_not_discard_the_focused_clients_key() {
    let mut rig = Rig::new("background-disconnect");
    let mut focused = Client::prepared(&mut rig);
    focused.commit_pixels();
    focused.await_focus(&mut rig.host);
    let background = Client::prepared(&mut rig);
    rig.offer_after_empty_drain(Event::Key(30, true));
    drop(background);
    rig.host.tick().unwrap();
    rig.drain();
    assert_eq!(keys(&focused.events(&mut rig.host)), [(30, 1)]);
}

#[test]
fn same_live_client_remap_preserves_its_pending_key() {
    let mut rig = Rig::new("same-client-remap");
    let mut client = Client::prepared(&mut rig);
    client.commit_pixels();
    client.await_focus(&mut rig.host);
    rig.offer_after_empty_drain(Event::Key(30, true));
    client.send(8, 1, &[0, 0, 0]);
    client.send(8, 6, &[]);
    client.events(&mut rig.host);
    client.send(8, 6, &[]);
    let serial = client
        .events(&mut rig.host)
        .iter()
        .find_map(|(id, op, body)| (*id == 9 && *op == 0).then(|| word(body, 0)))
        .expect("fresh configure after unmap");
    client.send(9, 4, &[serial]);
    client.send(8, 1, &[13, 0, 0]);
    client.send(8, 6, &[]);
    client.await_focus(&mut rig.host);
    rig.drain();
    assert_eq!(keys(&client.events(&mut rig.host)), [(30, 1)]);
}

#[test]
fn admission_waits_for_first_focus_and_rejects_a_disconnected_owner() {
    let mut rig = Rig::new("no-owner");
    let mut client = Client::prepared(&mut rig);
    rig.inbox
        .push_attached(Event::Key(30, true), || rig.output.token());
    assert_eq!(
        rig.inbox.metrics().1,
        0,
        "unfocused startup has no input owner"
    );
    client.commit_pixels();
    client.await_focus(&mut rig.host);
    drop(client);
    rig.host.tick().unwrap();
    rig.inbox
        .push_attached(Event::Key(31, true), || rig.output.token());
    assert_eq!(
        rig.inbox.metrics().1,
        0,
        "disconnected owner cannot admit input"
    );
    let mut successor = Client::prepared(&mut rig);
    successor.commit_pixels();
    successor.await_focus(&mut rig.host);
    rig.inbox
        .push_attached(Event::Key(32, true), || rig.output.token());
    rig.drain();
    assert_eq!(keys(&successor.events(&mut rig.host)), [(32, 1)]);
}

#[test]
fn disconnect_retires_the_entire_key_button_motion_and_scroll_batch() {
    let mut rig = Rig::new("mixed-batch");
    let mut old = Client::prepared(&mut rig);
    old.commit_pixels();
    old.await_focus(&mut rig.host);
    let mut successor = Client::prepared(&mut rig);
    rig.offer_after_empty_drain(Event::Key(29, true));
    for event in [
        Event::Pointer(1.0, 0.0, 0x110, true, 0.0),
        Event::Pointer(0.0, 0.0, 0, false, 0.0),
        Event::Scroll(1.0, 0.0, 2.0, 3.0),
    ] {
        rig.inbox.push_attached(event, || rig.output.token());
    }
    drop(old);
    successor.commit_pixels();
    successor.await_focus(&mut rig.host);
    successor.send(7, 0, &[14]);
    successor.events(&mut rig.host);
    rig.drain();
    let stale = successor.events(&mut rig.host);
    assert!(keys(&stale).is_empty());
    assert!(!stale.iter().any(|(id, _, _)| *id == 14));
    assert_eq!(rig.inbox.metrics().0.dropped, 4);
    rig.inbox
        .push_attached(Event::Key(31, true), || rig.output.token());
    rig.inbox
        .push_attached(Event::Pointer(1.0, 0.0, 0x111, true, 0.0), || {
            rig.output.token()
        });
    rig.drain();
    let fresh = successor.events(&mut rig.host);
    assert_eq!(keys(&fresh), [(31, 1)]);
    assert!(fresh.iter().any(|(id, op, body)| {
        *id == 14 && *op == 3 && (word(body, 2), word(body, 3)) == (0x111, 1)
    }));
}

#[test]
fn late_former_owner_disconnect_does_not_discard_successor_input() {
    let mut rig = Rig::new("late-owner");
    let mut old = Client::prepared(&mut rig);
    old.commit_pixels();
    old.await_focus(&mut rig.host);
    let mut successor = Client::prepared(&mut rig);
    old.send(8, 1, &[0, 0, 0]);
    old.send(8, 6, &[]);
    successor.commit_pixels();
    successor.await_focus(&mut rig.host);
    rig.offer_after_empty_drain(Event::Key(30, true));
    drop(old);
    rig.host.tick().unwrap();
    rig.drain();
    assert_eq!(keys(&successor.events(&mut rig.host)), [(30, 1)]);
}

struct BlockedTarget {
    block: Arc<AtomicBool>,
    entered: mpsc::Sender<()>,
    release: mpsc::Receiver<()>,
}
impl Target for BlockedTarget {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        if self.block.load(Ordering::Acquire) {
            self.entered.send(()).unwrap();
            self.release.recv_timeout(Duration::from_secs(3)).unwrap();
        }
        Ok(())
    }
}

#[test]
fn client_scoped_admission_does_not_wait_for_a_blocked_surface_swap() {
    let block = Arc::new(AtomicBool::new(false));
    let (entered_tx, entered_rx) = mpsc::channel();
    let (release_tx, release_rx) = mpsc::channel();
    let mut rig = Rig::with_target(
        "blocked-swap",
        Box::new(BlockedTarget {
            block: block.clone(),
            entered: entered_tx,
            release: release_rx,
        }),
    );
    let mut client = Client::prepared(&mut rig);
    client.commit_pixels();
    client.await_focus(&mut rig.host);
    let output = rig.output.clone();
    let pending = rig.inbox.clone();
    let token = output.token();
    block.store(true, Ordering::Release);
    client.send(8, 1, &[13, 0, 0]);
    client.send(8, 6, &[]);
    let worker = thread::spawn(move || {
        thread::sleep(rig.host.frame_wait());
        rig.host.tick().unwrap();
        rig
    });
    entered_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    let (admitted_tx, admitted_rx) = mpsc::channel();
    let admission = thread::spawn(move || {
        pending.push_attached(Event::Key(30, true), || output.token());
        admitted_tx.send(output.token()).unwrap();
    });
    let during_swap = admitted_rx.recv_timeout(Duration::from_millis(250));
    block.store(false, Ordering::Release);
    release_tx.send(()).unwrap();
    let mut rig = worker.join().unwrap();
    admission.join().unwrap();
    assert_eq!(
        during_swap.expect("client admission waited for render"),
        token
    );
    rig.drain();
    assert_eq!(keys(&client.events(&mut rig.host)), [(30, 1)]);
}
