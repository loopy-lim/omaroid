//! Run the real Loopy parent protocol implementation for an isolated Hyprland probe.
//! Headless processing is reference evidence, never Android GPU presentation proof.
use loopy_wayland::{display_target::DisplayTarget, pixels::Layout, server::{Host, Target}};
use std::{hash::{Hash, Hasher}, io::{self, BufRead, Write}, path::Path, sync::{mpsc, Arc, Mutex, atomic::{AtomicBool, AtomicU64, Ordering}}, thread, time::{Duration, Instant}};

fn fixture_input(host: &mut Host, command: &str) {
    // Only fixed, synthetic events in an owned VM fixture; no input recording.
    if command == "click" {
        host.pointer(320.0, 180.0, 0x110, true, 0.0);
        host.pointer(320.0, 180.0, 0x110, false, 0.0);
    } else if command == "type" {
        for code in [38, 24, 24, 25, 21, 28] { host.key(code, true); host.key(code, false); }
    } else if let Some((action, value)) = command.split_once(':') {
        if let Ok(number @ 1..=10) = value.parse::<u32>() {
            if action != "workspace" && action != "move" { return; }
            let key = if number == 10 { 11 } else { number + 1 };
            host.key(125, true);
            if action == "move" { host.key(42, true); }
            host.key(key, true); host.key(key, false);
            if action == "move" { host.key(42, false); }
            host.key(125, false);
        }
    }
}

struct FixtureTarget(Arc<AtomicBool>);
impl Target for FixtureTarget {
    fn dimensions(&self) -> (i32, i32) { (640, 360) }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> io::Result<()> {
        let samples = [(0, 0), (639, 0), (0, 359), (639, 359), (320, 180)];
        if (layout.width, layout.height) == (640, 360) && samples.iter().all(|&(x, y)| {
            let offset = layout.offset + y * layout.stride + x * 4;
            data.get(offset..offset + 4) == Some(&[0, 0, 255, 255][..])
        }) {
            self.0.store(true, Ordering::Release);
        }
        Ok(())
    }
}

struct OrientationTarget(Arc<AtomicBool>);
impl Target for OrientationTarget {
    fn dimensions(&self) -> (i32, i32) { (640, 360) }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> io::Result<()> {
        if (layout.width, layout.height) != (640, 360) { return Ok(()); }
        // An independent real Qt client paints red above green. Sample only its
        // fixed public fixture; the compositor must preserve the client origin.
        let top = [0, 0, 255, 255];
        let bottom = [0, 255, 0, 255];
        if [80, 320, 560].iter().all(|&x| {
            let a = layout.offset + 48 * layout.stride + x * 4;
            let b = layout.offset + 312 * layout.stride + x * 4;
            data.get(a..a + 4) == Some(top.as_slice()) &&
                data.get(b..b + 4) == Some(bottom.as_slice())
        }) { self.0.store(true, Ordering::Release); }
        Ok(())
    }
}

struct SceneTarget {
    renders: Arc<AtomicU64>,
    colored: Arc<AtomicBool>,
    changes: Arc<AtomicU64>,
    terminal_background: Arc<AtomicBool>,
    previous: Mutex<Option<u64>>,
}
impl Target for SceneTarget {
    fn dimensions(&self) -> (i32, i32) { (640, 360) }
    fn render(&mut self, layout: &Layout, data: &[u8]) -> io::Result<()> {
        // This mode is only for fresh, owned VM clients. Emit aggregate metrics.
        let mut digest = std::collections::hash_map::DefaultHasher::new();
        data.hash(&mut digest);
        let next = digest.finish();
        let mut previous = self.previous.lock().map_err(|_| io::Error::other("fixture metric lock"))?;
        if previous.is_some_and(|old| old != next) { self.changes.fetch_add(1, Ordering::Relaxed); }
        *previous = Some(next);
        let mut terminal_samples = 0;
        for y in (0..layout.height).step_by(8) {
            for x in (0..layout.width).step_by(8) {
                let at = layout.offset + y * layout.stride + x * 4;
                if data.get(at..at + 3).is_some_and(|p| p.iter().any(|c| *c != 0)) {
                    self.colored.store(true, Ordering::Release);
                }
                if data.get(at..at + 4).is_some_and(|p| {
                    (i32::from(p[0]) - 34).abs() <= 1 && (i32::from(p[1]) - 17).abs() <= 1 && p[2] <= 1 && p[3] >= 200
                }) { terminal_samples += 1; }
            }
        }
        self.renders.fetch_add(1, Ordering::Relaxed);
        if terminal_samples >= 100 { self.terminal_background.store(true, Ordering::Release); }
        Ok(())
    }
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let arguments: Vec<_> = std::env::args().collect();
    if arguments.len() != 3 && arguments.len() != 4 {
        return Err("usage: omarchy_parent PRIVATE_SOCKET SECONDS [pixel-fixture|scene-fixture|orientation-fixture]".into());
    }
    let seconds: u64 = arguments[2].parse()?;
    if !(1..=60).contains(&seconds) {
        return Err("probe duration must be 1..60 seconds".into());
    }
    let matched = Arc::new(AtomicBool::new(false));
    let renders = Arc::new(AtomicU64::new(0));
    let colored = Arc::new(AtomicBool::new(false));
    let changes = Arc::new(AtomicU64::new(0));
    let terminal_background = Arc::new(AtomicBool::new(false));
    let mut host = if arguments.len() == 4 {
        let target: Box<dyn Target> = match arguments[3].as_str() {
            "pixel-fixture" => Box::new(FixtureTarget(matched.clone())),
            "orientation-fixture" => Box::new(OrientationTarget(matched.clone())),
            "scene-fixture" => Box::new(SceneTarget { renders: renders.clone(), colored: colored.clone(), changes: changes.clone(), terminal_background: terminal_background.clone(), previous: Mutex::new(None) }),
            _ => return Err("unknown owned fixture".into()),
        };
        Host::new(Path::new(&arguments[1]), target)?
    } else {
        let (target, _control) = DisplayTarget::headless(640, 360)?;
        Host::new(Path::new(&arguments[1]), Box::new(target))?
    };
    println!("loopy-parent-ready pid={} size=640x360", std::process::id());
    io::stdout().flush()?;
    let (send, receive) = mpsc::sync_channel::<String>(32);
    thread::spawn(move || {
        for line in io::stdin().lock().lines().map_while(Result::ok) {
            if line.len() <= 32 && send.send(line).is_err() { break; }
        }
    });
    let deadline = Instant::now() + Duration::from_secs(seconds);
    while Instant::now() < deadline {
        while let Ok(command) = receive.try_recv() { fixture_input(&mut host, &command); }
        host.tick()?;
        thread::sleep(Duration::from_millis(1));
    }
    println!("headless_frames={} fixture_pixel_match={} scene_renders={} scene_colored={} scene_changes={} terminal_background={} client_error={:?}",
        host.frames(), matched.load(Ordering::Acquire), renders.load(Ordering::Acquire),
        colored.load(Ordering::Acquire), changes.load(Ordering::Acquire), terminal_background.load(Ordering::Acquire), host.client_error());
    Ok(())
}
