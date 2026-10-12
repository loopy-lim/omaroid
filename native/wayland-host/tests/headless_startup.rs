#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;
use loopy_wayland::display_target::DisplayTarget;

struct LargeWindow(Arc<Mutex<Vec<u8>>>);
impl Target for LargeWindow {
    fn dimensions(&self) -> (i32, i32) {
        (1920, 1152)
    }
    fn render(&mut self, layout: &Layout, bytes: &[u8]) -> std::io::Result<()> {
        assert_eq!((layout.width, layout.height), (1920, 1152));
        let mut pixels = self.0.lock().unwrap();
        pixels.resize(1920 * 1152 * 4, 0);
        layout
            .copy_rgba(bytes, &mut pixels, 1920, 1152, 1920 * 4)
            .map_err(|e| std::io::Error::other(format!("{e:?}")))
    }
}
fn configured(events: &[(u32, u16, Vec<u8>)], size: (u32, u32)) -> u32 {
    assert!(
        events
            .iter()
            .any(|(id, op, b)| *id == 10 && *op == 0 && (word(b, 0), word(b, 1)) == size),
        "expected xdg geometry {size:?}"
    );
    events
        .iter()
        .find_map(|(id, op, b)| (*id == 9 && *op == 0).then(|| word(b, 0)))
        .expect("configure serial is flushed without waiting for its ack")
}
#[test]
fn large_headless_startup_flushes_configures_and_frames_across_attachment() {
    for attach_before_ack in [true, false] {
        let suffix = if attach_before_ack { "early" } else { "late" };
        let (target, control) = DisplayTarget::headless(1280, 720).unwrap();
        let mut desktop =
            Desktop::with_target(&format!("large-headless-{suffix}"), Box::new(target));
        bind(&mut desktop.stream, &desktop.globals, "wl_output", 11, 2);
        desktop.send(8, 6, &[]);
        let serial = configured(&desktop.events(), (1280, 720));
        let pixels = Arc::new(Mutex::new(vec![]));
        let replacement;
        if attach_before_ack {
            control
                .attach(Box::new(LargeWindow(pixels.clone())))
                .unwrap();
            let events = desktop.events();
            replacement = configured(&events, (1920, 1152));
            assert!(events.iter().any(|(id, op, b)| *id == 11
                && *op == 1
                && (word(b, 1), word(b, 2)) == (1920, 1152)));
        } else {
            replacement = 0;
        }
        desktop.send(9, 4, &[serial]); // wlroots may ack the earlier configure first.
        let path =
            std::env::temp_dir().join(format!("loopy-headless-{suffix}-{}", std::process::id()));
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create_new(true)
            .open(&path)
            .unwrap();
        std::fs::remove_file(path).unwrap();
        let size = 1280 * 720 * 4;
        file.set_len(size).unwrap();
        file.write_all_at(&[10, 20, 30, 255].repeat(1280 * 720), 0)
            .unwrap();
        send_fd(
            &desktop.stream,
            5,
            0,
            &words(&[12, size as u32]),
            file.as_raw_fd(),
        );
        desktop.send(12, 0, &[13, 0, 1280, 720, 1280 * 4, 1]);
        desktop.send(12, 1, &[]);
        desktop.send(8, 1, &[13, 0, 0]);
        desktop.send(8, 3, &[14]);
        desktop.send(8, 6, &[]);
        let deadline = Instant::now() + Duration::from_secs(2);
        let mut observed = vec![];
        while !observed.iter().any(|(id, op, _)| *id == 14 && *op == 0) && Instant::now() < deadline
        {
            observed.extend(desktop.events());
            thread::sleep(Duration::from_millis(2));
        }
        assert_eq!(desktop.host.frames(), 1);
        assert!(
            observed.iter().any(|(id, op, _)| *id == 13 && *op == 0),
            "shm release reaches nested backend"
        );
        assert!(
            observed.iter().any(|(id, op, _)| *id == 14 && *op == 0),
            "frame callback reaches nested backend"
        );
        let replacement = if attach_before_ack {
            replacement
        } else {
            control
                .attach(Box::new(LargeWindow(pixels.clone())))
                .unwrap();
            configured(&desktop.events(), (1920, 1152))
        };
        desktop.send(9, 4, &[replacement]);
        desktop.events();
        let deadline = Instant::now() + Duration::from_secs(2);
        while pixels.lock().unwrap().is_empty() && Instant::now() < deadline {
            desktop.events();
            thread::sleep(Duration::from_millis(2));
        }
        let pixels = pixels.lock().unwrap();
        assert_eq!(pixels.len(), 1920 * 1152 * 4);
        assert_eq!(&pixels[..4], &[30, 20, 10, 255]);
        assert_eq!(&pixels[(720 * 1920) * 4..(720 * 1920) * 4 + 4], &[0; 4]);
        assert!(desktop.host.client_error().is_empty());
    }
}
