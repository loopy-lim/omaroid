#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;
use loopy_wayland::display_target::DisplayTarget;

struct LostWindow(Arc<AtomicBool>);
impl Target for LostWindow {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        if self.0.load(Ordering::Acquire) {
            Err(std::io::Error::other("abandoned Surface"))
        } else {
            Ok(())
        }
    }
}
#[test]
fn abandoned_surface_does_not_disconnect_the_owned_wayland_session() {
    let failed = Arc::new(AtomicBool::new(false));
    let (target, control) = DisplayTarget::attached(Box::new(LostWindow(failed.clone()))).unwrap();
    let mut desktop = Desktop::with_target("surface-abandoned", Box::new(target));
    desktop.map();
    failed.store(true, Ordering::Release);
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    desktop.events();
    assert_eq!(control.token(), 0, "the failed native window is released");
    assert!(desktop.host.client_error().is_empty());
    let restored = Arc::new(Mutex::new(vec![0; 8]));
    control.attach(Box::new(Memory(restored.clone()))).unwrap();
    thread::sleep(Duration::from_millis(20));
    desktop.events();
    assert_eq!(
        *restored.lock().unwrap(),
        [30, 20, 10, 255, 60, 50, 40, 255]
    );
}

struct GeometryLostWindow(Arc<Mutex<(i32, i32)>>);
impl Target for GeometryLostWindow {
    fn dimensions(&self) -> (i32, i32) {
        *self.0.lock().unwrap()
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        if *self.0.lock().unwrap() != (2, 1) {
            Err(std::io::Error::other("abandoned Surface geometry"))
        } else {
            Ok(())
        }
    }
}
#[test]
fn invalid_surface_geometry_exposes_failure_without_another_guest_commit() {
    for (index, invalid) in [(0, 0), (-19, -19), (i32::MAX, i32::MAX)]
        .into_iter()
        .enumerate()
    {
        let geometry = Arc::new(Mutex::new((2, 1)));
        let (target, control) =
            DisplayTarget::attached(Box::new(GeometryLostWindow(geometry.clone()))).unwrap();
        let mut desktop =
            Desktop::with_target(&format!("surface-geometry-{index}"), Box::new(target));
        desktop.map();
        *geometry.lock().unwrap() = invalid;
        let deadline = Instant::now() + Duration::from_millis(200);
        while control.token() != 0 && Instant::now() < deadline {
            desktop.events();
            thread::sleep(Duration::from_millis(2));
        }
        assert_eq!(
            control.token(),
            0,
            "invalid geometry must reach producer failure"
        );
        assert_eq!(control.error(), "abandoned Surface geometry");
        assert!(desktop.host.client_error().is_empty());
        let restored = Arc::new(Mutex::new(vec![0; 8]));
        control.attach(Box::new(Memory(restored.clone()))).unwrap();
        thread::sleep(Duration::from_millis(20));
        desktop.events();
        assert_eq!(
            *restored.lock().unwrap(),
            [30, 20, 10, 255, 60, 50, 40, 255]
        );
    }
}

#[test]
fn detached_surface_keeps_wire_client_and_latest_pixels_for_new_surface() {
    let original = Arc::new(Mutex::new(vec![0; 8]));
    let (target, control) = DisplayTarget::attached(Box::new(Memory(original.clone()))).unwrap();
    let mut desktop = Desktop::with_target("surface-rebind", Box::new(target));
    desktop.map();
    let original_token = control.token();
    assert!(control.detach(original_token));
    assert!(
        !control.detach(original_token),
        "detach consumes its own token"
    );
    let path = std::env::temp_dir().join(format!("loopy-headless-pixels-{}", std::process::id()));
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&path)
        .unwrap();
    std::fs::remove_file(path).unwrap();
    file.set_len(8).unwrap();
    file.write_all_at(&[90, 80, 70, 255, 60, 50, 40, 255], 0)
        .unwrap();
    send_fd(&desktop.stream, 5, 0, &words(&[13, 8]), file.as_raw_fd());
    desktop.send(13, 0, &[14, 0, 2, 1, 8, 1]);
    desktop.send(13, 1, &[]);
    desktop.send(8, 1, &[14, 0, 0]);
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    desktop.events();
    assert_eq!(desktop.host.frames(), 2, "headless commits are serviced");
    let replacement = Arc::new(Mutex::new(vec![0; 8]));
    let replacement_token = control
        .attach(Box::new(Memory(replacement.clone())))
        .unwrap();
    assert_ne!(replacement_token, original_token);
    assert!(
        !control.detach(original_token),
        "late old-Activity detach must not remove the new surface"
    );
    let deadline = Instant::now() + Duration::from_secs(1);
    while replacement.lock().unwrap().iter().all(|b| *b == 0) && Instant::now() < deadline {
        desktop.events();
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(
        *replacement.lock().unwrap(),
        [70, 80, 90, 255, 40, 50, 60, 255]
    );
    assert_eq!(
        *original.lock().unwrap(),
        [30, 20, 10, 255, 60, 50, 40, 255],
        "headless updates do not draw the released window"
    );
    desktop.send(7, 1, &[15]);
    desktop.events();
    desktop.host.key(30, true);
    assert!(
        desktop
            .events()
            .iter()
            .any(|(id, op, b)| *id == 15 && *op == 3 && word(b, 2) == 30),
        "the same focused client receives input after reattachment"
    );
    desktop.send(7, 0, &[16]);
    desktop.events();
    desktop.host.scroll(1.5, 0.5, 12.5, 20.0);
    let events = desktop.events();
    for (axis, value) in [(0, 5120), (1, 3200)] {
        assert!(
            events.iter().any(|(id, op, b)| *id == 16
                && *op == 4
                && (word(b, 1), word(b, 2)) == (axis, value)),
            "both genuine Wayland scroll axes"
        );
    }
}

#[test]
fn attachment_tokens_do_not_repeat_across_owned_sessions() {
    let first = Arc::new(Mutex::new(vec![0; 8]));
    let (_, first) = DisplayTarget::attached(Box::new(Memory(first))).unwrap();
    let token = first.token();
    let second = Arc::new(Mutex::new(vec![0; 8]));
    let (_, second) = DisplayTarget::attached(Box::new(Memory(second))).unwrap();
    assert_ne!(second.token(), token);
    assert!(!second.detach(token));
}
