#[allow(dead_code, unused_imports)]
mod common;
use common::*;

#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use desktop::Desktop;

struct Resizable(Arc<Mutex<(i32, i32, Vec<u8>)>>);
impl Target for Resizable {
    fn dimensions(&self) -> (i32, i32) {
        let target = self.0.lock().unwrap();
        (target.0, target.1)
    }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> std::io::Result<()> {
        let mut target = self.0.lock().unwrap();
        let (width, height) = (target.0 as usize, target.1 as usize);
        assert_eq!((layout.width, layout.height), (width, height));
        target.2.resize(width * height * 4, 0);
        layout
            .copy_rgba(data, &mut target.2, width, height, width * 4)
            .map_err(|e| std::io::Error::other(format!("{e:?}")))
    }
}

fn resize_serial(events: &[(u32, u16, Vec<u8>)], size: (u32, u32)) -> u32 {
    assert!(
        events
            .iter()
            .any(|(id, op, b)| *id == 10 && *op == 0 && (word(b, 0), word(b, 1)) == size),
        "the existing desktop must receive the new Surface dimensions"
    );
    events
        .iter()
        .find_map(|(id, op, b)| (*id == 9 && *op == 0).then(|| word(b, 0)))
        .expect("new xdg configure serial")
}

#[test]
fn resized_target_reconfigures_output_and_repaints_retained_image() {
    let target = Arc::new(Mutex::new((2, 1, vec![])));
    let mut desktop = Desktop::with_target("resize", Box::new(Resizable(target.clone())));
    let initial = desktop.map();
    bind(&mut desktop.stream, &desktop.globals, "wl_output", 13, 2);
    desktop.events();
    {
        let mut target = target.lock().unwrap();
        (target.0, target.1) = (4, 3);
    }
    let events = desktop.events();
    let serial = resize_serial(&events, (4, 3));
    assert_ne!(serial, initial);
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 13 && *op == 1 && (word(b, 1), word(b, 2)) == (4, 3)));
    assert!(events.iter().any(|(id, op, _)| *id == 13 && *op == 2));
    let deadline = Instant::now() + Duration::from_secs(1);
    while desktop.host.frames() < 2 && Instant::now() < deadline {
        desktop.events();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(
        desktop.host.frames(),
        2,
        "resize repaints without a client commit"
    );
    {
        let target = target.lock().unwrap();
        assert_eq!(&target.2[..8], &[30, 20, 10, 255, 60, 50, 40, 255]);
        assert!(target.2[8..].iter().all(|b| *b == 0), "new area is cleared");
    }
    desktop.send(9, 4, &[serial]);
    let path = std::env::temp_dir().join(format!("loopy-resized-pixels-{}", std::process::id()));
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&path)
        .unwrap();
    std::fs::remove_file(path).unwrap();
    file.set_len(48).unwrap();
    file.write_all_at(&[90, 80, 70, 255].repeat(12), 0).unwrap();
    send_fd(&desktop.stream, 5, 0, &words(&[14, 48]), file.as_raw_fd());
    desktop.send(14, 0, &[15, 0, 4, 3, 16, 1]);
    desktop.send(14, 1, &[]);
    desktop.send(8, 1, &[15, 0, 0]);
    desktop.send(8, 6, &[]);
    let deadline = Instant::now() + Duration::from_secs(1);
    while desktop.host.frames() < 3 && Instant::now() < deadline {
        desktop.events();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(desktop.host.frames(), 3);
    assert_eq!(target.lock().unwrap().2, [70, 80, 90, 255].repeat(12));
    desktop.events();
    assert!(
        !desktop
            .events()
            .iter()
            .any(|(id, op, _)| *id == 9 && *op == 0),
        "unchanged dimensions must not continuously configure the desktop"
    );
}

#[test]
fn zero_extent_pauses_rendering_and_recovers_without_client_reconnect() {
    let target = Arc::new(Mutex::new((2, 1, vec![])));
    let mut desktop = Desktop::with_target("resize-zero", Box::new(Resizable(target.clone())));
    desktop.map();
    target.lock().unwrap().1 = 0;
    let events = desktop.events();
    assert!(!events.iter().any(|(id, op, _)| *id == 9 && *op == 0));
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    let events = desktop.events();
    assert_eq!(desktop.host.frames(), 1);
    assert!(
        !events.iter().any(|(id, op, _)| *id == 12 && *op == 0),
        "an unavailable target must not read and release a new buffer"
    );
    target.lock().unwrap().1 = 1;
    let mut events = desktop.events();
    assert_eq!(desktop.host.frames(), 2);
    events.extend(desktop.events()); // release is queued after the first sync callback.
    assert!(events.iter().any(|(id, op, _)| *id == 12 && *op == 0));
    assert!(
        !events.iter().any(|(id, op, _)| *id == 9 && *op == 0),
        "returning to the same dimensions does not require a new configure"
    );
}

#[test]
fn resizing_unmapped_output_waits_for_next_initial_commit() {
    let target = Arc::new(Mutex::new((2, 1, vec![])));
    let mut desktop = Desktop::with_target("resize-unmapped", Box::new(Resizable(target.clone())));
    desktop.map();
    desktop.send(8, 1, &[0, 0, 0]);
    desktop.send(8, 6, &[]);
    desktop.events();
    {
        let mut target = target.lock().unwrap();
        (target.0, target.1) = (3, 2);
    }
    assert!(
        !desktop
            .events()
            .iter()
            .any(|(id, op, _)| *id == 9 && *op == 0),
        "do not configure during wlroots' unmap sync"
    );
    desktop.send(8, 6, &[]);
    let serial = resize_serial(&desktop.events(), (3, 2));
    desktop.send(9, 4, &[serial]);
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    desktop.events();
    assert!(desktop.host.client_error().is_empty());
}

#[test]
fn pending_resize_configures_have_a_finite_limit() {
    let target = Arc::new(Mutex::new((2, 1, vec![])));
    let mut desktop = Desktop::with_target("resize-limit", Box::new(Resizable(target.clone())));
    desktop.map();
    for width in 3..67 {
        target.lock().unwrap().0 = width;
        resize_serial(&desktop.events(), (width as u32, 1));
    }
    target.lock().unwrap().0 = 67;
    desktop.host.tick().unwrap();
    assert!(desktop
        .host
        .client_error()
        .contains("pending configure limit"));
}

#[test]
fn consecutive_resizes_accept_each_sent_configure_until_acknowledged() {
    let target = Arc::new(Mutex::new((2, 1, vec![])));
    let mut desktop = Desktop::with_target("resize-acks", Box::new(Resizable(target.clone())));
    desktop.map();
    {
        let mut target = target.lock().unwrap();
        (target.0, target.1) = (4, 3);
    }
    let first = resize_serial(&desktop.events(), (4, 3));
    {
        let mut target = target.lock().unwrap();
        (target.0, target.1) = (3, 4);
    }
    let second = resize_serial(&desktop.events(), (3, 4));
    assert_ne!(first, second);
    desktop.send(9, 4, &[first]);
    desktop.events();
    desktop.send(9, 4, &[second]);
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    desktop.events();
    assert!(desktop.host.client_error().is_empty());
    desktop.send(9, 4, &[first]);
    desktop.host.tick().unwrap();
    assert!(
        desktop
            .host
            .client_error()
            .contains("unknown configure serial"),
        "an acknowledgement consumes that serial and all older configures"
    );
}

#[test]
fn output_disable_enable_repeats_xdg_initial_configure_handshake() {
    let mut desktop = Desktop::new("remap");
    let first_serial = desktop.map();
    desktop.send(8, 1, &[0, 0, 0]);
    desktop.send(8, 6, &[]);
    let events = desktop.events();
    assert!(
        !events.iter().any(|(id, op, _)| *id == 9 && *op == 0),
        "wlroots ignores configure events during its unmap sync; wait for initial commit"
    );
    let next_serial = desktop.configure();
    assert_ne!(next_serial, first_serial);
    desktop.send(9, 4, &[next_serial]);
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    let deadline = Instant::now() + Duration::from_secs(1);
    while desktop.host.frames() < 2 && Instant::now() < deadline {
        desktop.events();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(
        desktop.host.frames(),
        2,
        "re-enabled output must render again"
    );
}

#[test]
fn unmapped_output_requires_a_new_configure_acknowledgement() {
    let mut desktop = Desktop::new("unacked-remap");
    desktop.map();
    desktop.send(8, 1, &[0, 0, 0]);
    desktop.send(8, 6, &[]);
    desktop.events();
    desktop.configure();
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    desktop.host.tick().unwrap();
    assert!(
        desktop
            .host
            .client_error()
            .contains("buffer before configure acknowledgement"),
        "the old mapping's acknowledgement cannot authorize a new buffer"
    );
}

#[test]
fn desktop_evdev_modifiers_and_pointer_events_preserve_surface_coordinates() {
    let mut desktop = Desktop::new("input");
    desktop.map();
    desktop.send(7, 1, &[13]);
    desktop.send(7, 0, &[14]);
    let events = desktop.events();
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 13 && *op == 1 && word(b, 1) == 8));
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 14 && *op == 0 && word(b, 1) == 8));
    // Standard XKB real modifier bits: Shift, Lock, Control, Mod1, ..., Mod4.
    for (key, pressed, depressed, locked) in [
        (42, true, 1, 0),
        (29, true, 5, 0),
        (56, true, 13, 0),
        (125, true, 77, 0),
        (58, true, 77, 2),
        (58, false, 77, 2),
        (42, false, 76, 2),
        (29, false, 72, 2),
        (56, false, 64, 2),
        (125, false, 0, 2),
        (58, true, 0, 0),
        (58, false, 0, 0),
    ] {
        desktop.host.key(key, pressed);
        let events = desktop.events();
        assert!(events.iter().any(|(id, op, b)| *id == 13
            && *op == 3
            && word(b, 2) == key
            && word(b, 3) == u32::from(pressed)));
        assert!(
            events.iter().any(|(id, op, b)| *id == 13
                && *op == 4
                && (word(b, 1), word(b, 2), word(b, 3), word(b, 4)) == (depressed, 0, locked, 0)),
            "modifier state after evdev key {key}"
        );
    }
    desktop.host.pointer(1.5, 0.5, 0x110, true, 20.0);
    let events = desktop.events();
    assert!(
        events
            .iter()
            .any(|(id, op, b)| *id == 14 && *op == 2 && (word(b, 1), word(b, 2)) == (384, 128)),
        "desktop coordinates use 24.8 fixed point"
    );
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 14 && *op == 3 && (word(b, 2), word(b, 3)) == (0x110, 1)));
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 14 && *op == 4 && (word(b, 1), word(b, 2)) == (0, 5120)));
    assert!(events.iter().any(|(id, op, _)| *id == 14 && *op == 5));
    desktop.host.clear_input();
    let events = desktop.events();
    assert!(events
        .iter()
        .any(|(id, op, b)| *id == 14 && *op == 3 && (word(b, 2), word(b, 3)) == (0x110, 0)));
}
