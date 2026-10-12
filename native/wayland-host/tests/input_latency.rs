#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;

/// A swap blocked by display backpressure must not retain already queued input.
struct BackpressuredTarget {
    stream: Arc<Mutex<Option<UnixStream>>>,
    delivered_before_swap: Arc<AtomicBool>,
}
impl Target for BackpressuredTarget {
    fn dimensions(&self) -> (i32, i32) {
        (2, 1)
    }
    fn render(&mut self, _: &Layout, _: &[u8]) -> std::io::Result<()> {
        let mut stream = self.stream.lock().unwrap();
        if let Some(stream) = stream.as_mut() {
            // This models the client waiting for input while the display swap is blocked.
            let deadline = Instant::now() + Duration::from_millis(100);
            while Instant::now() < deadline {
                let mut header = [0; 8];
                if stream.read_exact(&mut header).is_err() {
                    break;
                }
                let id = u32::from_ne_bytes(header[..4].try_into().unwrap());
                let packed = u32::from_ne_bytes(header[4..].try_into().unwrap());
                let mut body = vec![0; (packed >> 16) as usize - 8];
                stream.read_exact(&mut body)?;
                if id == 13 && packed as u16 == 3 && word(&body, 2) == 30 && word(&body, 3) == 1 {
                    self.delivered_before_swap.store(true, Ordering::Release);
                    break;
                }
            }
        }
        Ok(())
    }
}

#[test]
fn keyboard_is_delivered_before_backpressured_frame_swap() {
    let probe = Arc::new(Mutex::new(None));
    let delivered = Arc::new(AtomicBool::new(false));
    let mut desktop = Desktop::with_target(
        "input-before-swap",
        Box::new(BackpressuredTarget {
            stream: probe.clone(),
            delivered_before_swap: delivered.clone(),
        }),
    );
    desktop.map();
    desktop.send(7, 1, &[13]);
    desktop.events(); // Drain the initial keymap and focus, including the SCM_RIGHTS FD.
    let stream = desktop.stream.try_clone().unwrap();
    stream
        .set_read_timeout(Some(Duration::from_millis(100)))
        .unwrap();
    *probe.lock().unwrap() = Some(stream);
    desktop.send(8, 1, &[12, 0, 0]);
    desktop.send(8, 2, &[0, 0, 2, 1]);
    desktop.send(8, 6, &[]);
    thread::sleep(Duration::from_millis(20));
    desktop.host.key(30, true);
    desktop.host.tick().unwrap();
    assert!(
        delivered.load(Ordering::Acquire),
        "keyboard input waited for display frame swap"
    );
}
