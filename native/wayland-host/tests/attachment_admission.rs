use loopy_wayland::{
    display_target::DisplayTarget,
    input_queue::{Event, Inbox},
    pixels::Layout,
    server::Target,
};
use std::{
    sync::{
        atomic::{AtomicU64, Ordering},
        mpsc, Arc,
    },
    thread,
    time::Duration,
};

struct BlockedWindow {
    entered: mpsc::Sender<()>,
    release: mpsc::Receiver<bool>,
}
impl Target for BlockedWindow {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        self.entered.send(()).unwrap();
        if self.release.recv_timeout(Duration::from_secs(3)).unwrap() {
            Err(std::io::Error::other("abandoned Surface"))
        } else {
            Ok(())
        }
    }
}

#[test]
fn input_admission_and_attachment_check_do_not_wait_for_a_blocked_render() {
    let (entered_tx, entered_rx) = mpsc::channel();
    let (release_tx, release_rx) = mpsc::channel();
    let (mut target, control) = DisplayTarget::attached(Box::new(BlockedWindow {
        entered: entered_tx,
        release: release_rx,
    }))
    .unwrap();
    let token = control.token();
    let render = thread::spawn(move || target.render_scene(2, 1, &[]).unwrap());
    entered_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    let inbox = Arc::new(Inbox::new(8));
    let pending = inbox.clone();
    let (admitted_tx, admitted_rx) = mpsc::channel();
    let admission = thread::spawn(move || {
        // These are the JNI admission and attachmentActive reads, made while
        // the native Surface swap is deliberately still in progress.
        pending.push_attached(Event::Key(30, true), || control.token());
        let current = control.token();
        admitted_tx.send((current, control.token())).unwrap();
    });
    let during_render = admitted_rx.recv_timeout(Duration::from_millis(250));
    release_tx.send(false).unwrap();
    render.join().unwrap();
    admission.join().unwrap();
    assert_eq!(
        during_render.expect("JNI input admission waited for the native Surface swap"),
        (token, token)
    );
    assert_eq!(
        inbox.take_attached(|| token).events,
        vec![Event::Key(30, true)]
    );
}

struct EmptyWindow;
impl Target for EmptyWindow {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        Ok(())
    }
}

#[test]
fn failed_swap_input_cannot_replay_into_a_successor_attachment() {
    let (entered_tx, entered_rx) = mpsc::channel();
    let (release_tx, release_rx) = mpsc::channel();
    let (mut target, control) = DisplayTarget::attached(Box::new(BlockedWindow {
        entered: entered_tx,
        release: release_rx,
    }))
    .unwrap();
    let old = control.token();
    let inbox = Arc::new(Inbox::new(8));
    inbox.push_attached(Event::Key(29, true), || control.token());
    assert_eq!(
        inbox.take_attached(|| control.token()).events,
        [Event::Key(29, true)]
    );
    let render = thread::spawn(move || target.render_scene(2, 1, &[]).unwrap());
    entered_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    inbox.push_attached(Event::Key(30, true), || control.token());
    inbox.push_attached(Event::Pointer(1.0, 0.0, 272, true, 0.0), || control.token());
    release_tx.send(true).unwrap();
    render.join().unwrap();
    assert_eq!(
        control.token(),
        0,
        "abandoned Surface must retire admission"
    );
    // Replacement can arrive before the worker observes the headless interval.
    let successor = control.attach(Box::new(EmptyWindow)).unwrap();
    assert!(
        !control.detach(old),
        "stale detach must leave the successor attached"
    );
    assert_eq!(control.token(), successor);
    inbox.push_attached(Event::Key(31, true), || control.token());
    let batch = inbox.take_attached(|| control.token());
    assert!(
        batch.reset,
        "retired key/button holds must end before successor input"
    );
    assert_eq!(
        batch.events,
        [Event::Key(31, true)],
        "failed swap input leaked into replacement"
    );
    assert!(
        !inbox.take_attached(|| control.token()).reset,
        "generation reset must settle"
    );
}

#[test]
fn headless_drain_retires_input_and_rejects_new_admission() {
    let (_, control) = DisplayTarget::attached(Box::new(EmptyWindow)).unwrap();
    let inbox = Inbox::new(8);
    let token = control.token();
    inbox.push_attached(Event::Key(30, true), || control.token());
    assert!(control.detach(token));
    inbox.push_attached(Event::Key(31, true), || control.token());
    let headless = inbox.take_attached(|| control.token());
    assert!(headless.reset);
    assert!(headless.events.is_empty());
    let successor = control.attach(Box::new(EmptyWindow)).unwrap();
    inbox.push_attached(Event::Key(32, true), || control.token());
    let restored = inbox.take_attached(|| control.token());
    assert_eq!(restored.events, [Event::Key(32, true)]);
    assert_eq!(control.token(), successor);
    assert_eq!(
        inbox.metrics().0.dropped,
        1,
        "only the retired queued event is discarded"
    );
}

#[test]
fn attachment_change_without_successor_input_still_releases_retired_holds() {
    let (_, control) = DisplayTarget::attached(Box::new(EmptyWindow)).unwrap();
    let inbox = Inbox::new(8);
    inbox.push_attached(Event::Key(30, true), || control.token());
    assert_eq!(
        inbox.take_attached(|| control.token()).events,
        [Event::Key(30, true)]
    );
    control.attach(Box::new(EmptyWindow)).unwrap();
    let batch = inbox.take_attached(|| control.token());
    assert!(
        batch.reset,
        "replacement must release old holds even with no queued event"
    );
    assert!(batch.events.is_empty());
}

#[test]
fn attached_queue_keeps_motion_barriers_and_bounded_overflow_release() {
    let (_, control) = DisplayTarget::attached(Box::new(EmptyWindow)).unwrap();
    let inbox = Inbox::new(3);
    for event in [
        Event::Key(29, true),
        Event::Pointer(0.0, 0.0, 0, false, 0.0),
        Event::Pointer(1.0, 0.0, 0, false, 0.0),
        Event::Key(29, false),
    ] {
        inbox.push_attached(event, || control.token());
    }
    let batch = inbox.take_attached(|| control.token());
    assert!(!batch.reset);
    assert_eq!(
        batch.events,
        [
            Event::Key(29, true),
            Event::Pointer(1.0, 0.0, 0, false, 0.0),
            Event::Key(29, false)
        ]
    );
    for code in 30..34 {
        inbox.push_attached(Event::Key(code, true), || control.token());
    }
    let overflow = inbox.take_attached(|| control.token());
    assert!(overflow.reset);
    assert!(overflow.events.is_empty());
    inbox.push_attached(Event::Key(34, true), || control.token());
    assert_eq!(
        inbox.take_attached(|| control.token()).events,
        [Event::Key(34, true)]
    );
}

#[test]
fn token_snapshot_and_queue_mutation_cannot_discard_concurrent_successor_input() {
    let published = Arc::new(AtomicU64::new(1));
    let inbox = Arc::new(Inbox::new(8));
    inbox.push_attached(Event::Key(30, true), || published.load(Ordering::Acquire));
    let (read_tx, read_rx) = mpsc::channel();
    let (release_tx, release_rx) = mpsc::channel();
    let pending = inbox.clone();
    let current = published.clone();
    let drain = thread::spawn(move || {
        pending.take_attached(|| {
            let token = current.load(Ordering::Acquire);
            read_tx.send(()).unwrap();
            release_rx.recv_timeout(Duration::from_secs(1)).unwrap();
            token
        })
    });
    read_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    published.store(2, Ordering::Release);
    let pending = inbox.clone();
    let current = published.clone();
    let (attempt_tx, attempt_rx) = mpsc::channel();
    let (offered_tx, offered_rx) = mpsc::channel();
    let offer = thread::spawn(move || {
        attempt_tx.send(()).unwrap();
        pending.push_attached(Event::Key(31, true), || current.load(Ordering::Acquire));
        offered_tx.send(()).unwrap();
    });
    attempt_rx.recv_timeout(Duration::from_secs(1)).unwrap();
    // A publication may race the read, but its event must remain outside the
    // old drain until that drain has finished inspecting its queue generation.
    let raced_offer = offered_rx.recv_timeout(Duration::from_millis(50));
    release_tx.send(()).unwrap();
    let older = drain.join().unwrap();
    offer.join().unwrap();
    assert!(
        raced_offer.is_err(),
        "successor mutated the queue behind a stale token snapshot"
    );
    assert_eq!(older.events, [Event::Key(30, true)]);
    let successor = inbox.take_attached(|| published.load(Ordering::Acquire));
    assert!(successor.reset);
    assert_eq!(successor.events, [Event::Key(31, true)]);
}
