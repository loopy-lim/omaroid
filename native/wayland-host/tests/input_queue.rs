use loopy_wayland::input_queue::{Event, Inbox, DESKTOP_INPUT_CAPACITY};

#[test]
fn desktop_queue_preserves_a_bounded_keyboard_burst_while_the_renderer_is_busy() {
    let inbox = Inbox::new(DESKTOP_INPUT_CAPACITY);
    let mut expected = Vec::new();
    for _ in 0..2048 {
        inbox.push(Event::Key(30, true));
        inbox.push(Event::Key(30, false));
        expected.push(Event::Key(30, true));
        expected.push(Event::Key(30, false));
    }
    let batch = inbox.take();
    assert!(
        !batch.reset,
        "a bounded Android key burst discarded earlier characters"
    );
    assert_eq!(batch.events, expected);
    let (counts, pending) = inbox.metrics();
    assert_eq!(
        (counts.offered, counts.drained, counts.dropped, pending),
        (4096, 4096, 0, 0)
    );
}

#[test]
fn overflow_diagnostics_account_for_every_discarded_event_without_key_contents() {
    let inbox = Inbox::new(2);
    inbox.push(Event::Key(30, true));
    inbox.push(Event::Key(30, false));
    inbox.push(motion(1.0, 2.0));
    let (counts, pending) = inbox.metrics();
    assert_eq!(
        (counts.offered, counts.dropped, counts.overflows, pending),
        (3, 3, 1, 0)
    );
    assert!(inbox.take().reset);
    inbox.push(Event::Key(31, true));
    inbox.reset();
    inbox.push(Event::Key(32, true));
    inbox.push(Event::Key(32, false));
    assert_eq!(
        inbox.take().events,
        vec![Event::Key(32, true), Event::Key(32, false)]
    );
    let (counts, pending) = inbox.metrics();
    assert_eq!(
        (
            counts.offered,
            counts.drained,
            counts.dropped,
            counts.resets
        ),
        (6, 2, 4, 1)
    );
    assert_eq!((counts.overflows, counts.peak, pending), (1, 2, 0));
}

#[test]
fn motion_coalescing_is_distinct_from_overflow_loss_and_drain_count() {
    let inbox = Inbox::new(3);
    inbox.push(Event::Key(30, true));
    inbox.push(motion(1.0, 2.0));
    inbox.push(motion(3.0, 4.0));
    inbox.push(Event::Key(30, false));
    let (counts, pending) = inbox.metrics();
    assert_eq!(
        (counts.offered, counts.coalesced, counts.dropped, pending),
        (4, 1, 0, 3)
    );
    let batch = inbox.take();
    assert!(!batch.reset);
    assert_eq!(batch.events.len(), 3);
    let (counts, pending) = inbox.metrics();
    assert_eq!(
        (counts.drained, counts.overflows, counts.peak, pending),
        (3, 0, 3, 0)
    );
}

#[test]
fn detach_reset_discards_old_presses_and_keeps_new_attachment_input() {
    let inbox = Inbox::new(256);
    inbox.push(Event::Key(42, true));
    inbox.reset();
    inbox.push(Event::Key(30, true));
    let batch = inbox.take();
    assert!(batch.reset);
    assert_eq!(batch.events, vec![Event::Key(30, true)]);
}

#[test]
fn a_lost_release_discards_older_queued_presses() {
    let inbox = Inbox::new(4);
    for code in 30..34 {
        inbox.push(Event::Key(code, true));
    }
    inbox.push(Event::Key(30, false)); // Queue full: this release cannot be retained.
    let batch = inbox.take();
    assert!(batch.reset);
    assert!(
        batch.events.is_empty(),
        "old key-down events must not follow release-all"
    );
    assert!(!inbox.take().reset);
}
#[test]
fn new_input_after_overflow_is_retained_after_the_reset() {
    let inbox = Inbox::new(1);
    inbox.push(Event::Key(30, true));
    inbox.push(Event::Key(30, false));
    inbox.push(Event::Key(31, true));
    let batch = inbox.take();
    assert!(batch.reset);
    assert_eq!(batch.events, vec![Event::Key(31, true)]);
}

fn motion(x: f64, y: f64) -> Event {
    Event::Pointer(x, y, 0, false, 0.0)
}

#[test]
fn mouse_flood_keeps_the_latest_position_and_a_held_modifier_release() {
    let inbox = Inbox::new(4);
    inbox.push(Event::Key(29, true));
    for x in 0..1000 {
        inbox.push(motion(f64::from(x), 50.0));
    }
    inbox.push(Event::Key(29, false));
    let batch = inbox.take();
    assert!(
        !batch.reset,
        "motion-only traffic must not release held keys"
    );
    assert_eq!(
        batch.events,
        vec![
            Event::Key(29, true),
            motion(999.0, 50.0),
            Event::Key(29, false)
        ]
    );
}

#[test]
fn key_button_and_both_scroll_forms_are_ordering_barriers() {
    let inbox = Inbox::new(256);
    for event in [
        motion(1.0, 1.0),
        motion(2.0, 2.0),
        Event::Key(30, true),
        motion(3.0, 3.0),
        motion(4.0, 4.0),
        Event::Pointer(4.0, 4.0, 272, true, 0.0),
        motion(5.0, 5.0),
        motion(6.0, 6.0),
        Event::Scroll(6.0, 6.0, 1.0, 2.0),
        motion(7.0, 7.0),
        motion(8.0, 8.0),
        Event::Pointer(8.0, 8.0, 0, false, 1.0),
        motion(9.0, 9.0),
        motion(10.0, 10.0),
        Event::Pointer(10.0, 10.0, 272, false, 0.0),
    ] {
        inbox.push(event);
    }
    let batch = inbox.take();
    assert!(!batch.reset);
    assert_eq!(
        batch.events,
        vec![
            motion(2.0, 2.0),
            Event::Key(30, true),
            motion(4.0, 4.0),
            Event::Pointer(4.0, 4.0, 272, true, 0.0),
            motion(6.0, 6.0),
            Event::Scroll(6.0, 6.0, 1.0, 2.0),
            motion(8.0, 8.0),
            Event::Pointer(8.0, 8.0, 0, false, 1.0),
            motion(10.0, 10.0),
            Event::Pointer(10.0, 10.0, 272, false, 0.0)
        ]
    );
}

#[test]
fn motion_coalesces_at_capacity_without_an_overflow_reset() {
    let inbox = Inbox::new(2);
    inbox.push(Event::Key(30, true));
    inbox.push(motion(1.0, 2.0));
    inbox.push(motion(3.0, 4.0));
    let batch = inbox.take();
    assert!(!batch.reset);
    assert_eq!(batch.events, vec![Event::Key(30, true), motion(3.0, 4.0)]);
}

#[test]
fn reset_discards_old_motion_and_keeps_only_new_generation_motion() {
    let inbox = Inbox::new(2);
    inbox.push(motion(1.0, 2.0));
    inbox.reset();
    inbox.push(motion(3.0, 4.0));
    inbox.push(motion(5.0, 6.0));
    let batch = inbox.take();
    assert!(batch.reset);
    assert_eq!(batch.events, vec![motion(5.0, 6.0)]);
    inbox.push(motion(7.0, 8.0));
    let next = inbox.take();
    assert!(!next.reset);
    assert_eq!(next.events, vec![motion(7.0, 8.0)]);
    assert_eq!(
        batch.events,
        vec![motion(5.0, 6.0)],
        "drained batch must not be mutated by later input"
    );
}

#[test]
fn pressed_without_button_is_not_pure_motion() {
    let inbox = Inbox::new(256);
    inbox.push(motion(1.0, 2.0));
    inbox.push(Event::Pointer(3.0, 4.0, 0, true, 0.0));
    inbox.push(motion(5.0, 6.0));
    inbox.push(motion(7.0, 8.0));
    assert_eq!(
        inbox.take().events,
        vec![
            motion(1.0, 2.0),
            Event::Pointer(3.0, 4.0, 0, true, 0.0),
            motion(7.0, 8.0)
        ]
    );
}
#[test]
fn input_wakes_a_waiting_worker_and_pending_input_never_waits() {
    use std::{
        sync::Arc,
        thread,
        time::{Duration, Instant},
    };
    let inbox = Arc::new(loopy_wayland::input_queue::Inbox::new(32));
    let producer = inbox.clone();
    let worker = thread::spawn(move || {
        thread::sleep(Duration::from_millis(10));
        producer.push(loopy_wayland::input_queue::Event::Pointer(
            1.0, 1.0, 0, false, 0.0,
        ));
    });
    let start = Instant::now();
    inbox.wait(Duration::from_secs(2));
    assert!(
        start.elapsed() < Duration::from_millis(500),
        "input slept until the frame polling timeout"
    );
    let start = Instant::now();
    inbox.wait(Duration::from_secs(2));
    assert!(
        start.elapsed() < Duration::from_millis(100),
        "already pending input was not consumed immediately"
    );
    worker.join().unwrap();
}
