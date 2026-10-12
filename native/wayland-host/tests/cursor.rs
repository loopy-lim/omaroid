#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;

fn flush(desktop: &mut Desktop) {
    thread::sleep(Duration::from_millis(20));
    desktop.events();
}

fn pointer(desktop: &mut Desktop) -> u32 {
    desktop.send(7, 0, &[13]);
    desktop
        .events()
        .iter()
        .find_map(|(id, op, body)| (*id == 13 && *op == 0).then(|| word(body, 0)))
        .unwrap()
}

fn cursor(desktop: &mut Desktop) {
    desktop.send(4, 0, &[14]);
    let path = std::env::temp_dir().join(format!(
        "loopy-cursor-{}-{:?}",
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
    file.set_len(4).unwrap();
    file.write_all_at(&[0, 0, 255, 255], 0).unwrap();
    send_fd(&desktop.stream, 5, 0, &words(&[15, 4]), file.as_raw_fd());
    desktop.send(15, 0, &[16, 0, 1, 1, 4, 0]);
    desktop.send(15, 1, &[]);
    desktop.send(14, 1, &[16, 0, 0]);
    desktop.send(14, 6, &[]); // Aquamarine commits before assigning the cursor role.
}

#[test]
fn cursor_moves_and_hides_without_a_new_desktop_frame() {
    let pixels = Arc::new(Mutex::new(vec![0; 8]));
    let mut desktop = Desktop::with_target("cursor-motion", Box::new(Memory(pixels.clone())));
    desktop.map();
    let serial = pointer(&mut desktop);
    cursor(&mut desktop);
    desktop.send(13, 0, &[serial, 14, 0, 0]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [255, 0, 0, 255, 60, 50, 40, 255]);
    let frames = desktop.host.frames();
    desktop.host.pointer(1.0, 0.0, 0, false, 0.0);
    flush(&mut desktop);
    assert!(
        desktop.host.frames() > frames,
        "cursor waited for the Linux compositor to redraw"
    );
    assert_eq!(*pixels.lock().unwrap(), [30, 20, 10, 255, 255, 0, 0, 255]);
    desktop.send(13, 0, &[serial, 0, 0, 0]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [30, 20, 10, 255, 60, 50, 40, 255]);
}

#[test]
fn committed_cursor_survives_a_round_trip_before_role_assignment_and_destroy_repaints() {
    let pixels = Arc::new(Mutex::new(vec![0; 8]));
    let mut desktop = Desktop::with_target("cursor-late-role", Box::new(Memory(pixels.clone())));
    desktop.map();
    let serial = pointer(&mut desktop);
    cursor(&mut desktop);
    flush(&mut desktop);
    desktop.host.pointer(1.0, 0.0, 0, false, 0.0);
    desktop.send(13, 0, &[serial, 14, 1, 0]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [255, 0, 0, 255, 60, 50, 40, 255]);
    desktop.send(14, 0, &[]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [30, 20, 10, 255, 60, 50, 40, 255]);
}

#[test]
fn stale_enter_serial_cannot_replace_or_hide_the_cursor() {
    let pixels = Arc::new(Mutex::new(vec![0; 8]));
    let mut desktop = Desktop::with_target("cursor-serial", Box::new(Memory(pixels.clone())));
    desktop.map();
    let serial = pointer(&mut desktop);
    cursor(&mut desktop);
    desktop.send(13, 0, &[serial.wrapping_sub(1), 14, 0, 0]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [30, 20, 10, 255, 60, 50, 40, 255]);
    desktop.send(13, 0, &[serial, 14, 0, 0]);
    flush(&mut desktop);
    desktop.send(13, 0, &[serial.wrapping_sub(1), 0, 0, 0]);
    flush(&mut desktop);
    assert_eq!(*pixels.lock().unwrap(), [255, 0, 0, 255, 60, 50, 40, 255]);
}

#[test]
fn cursor_role_cannot_be_reassigned_to_an_application_window() {
    let mut desktop = Desktop::new("cursor-role");
    desktop.map();
    let serial = pointer(&mut desktop);
    cursor(&mut desktop);
    desktop.send(13, 0, &[serial, 14, 0, 0]);
    flush(&mut desktop);
    desktop.send(6, 2, &[17, 14]);
    desktop.host.tick().unwrap();
    assert!(desktop.host.client_error().contains("role"));
}

#[test]
fn application_window_cannot_be_used_as_cursor() {
    let mut desktop = Desktop::new("cursor-application-role");
    desktop.map();
    let serial = pointer(&mut desktop);
    desktop.send(13, 0, &[serial, 8, 0, 0]);
    desktop.host.tick().unwrap();
    assert!(desktop.host.client_error().contains("role"));
}
