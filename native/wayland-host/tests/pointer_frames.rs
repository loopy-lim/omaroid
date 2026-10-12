#[allow(dead_code, unused_imports)]
mod common;
use common::*;

#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use desktop::Desktop;

// The nested wlroots seat suppresses duplicate motion coordinates. GTK 3 then
// delivers a pending motion/button at frame, OR flushes axes when none is pending.
// See the pinned upstream source URLs and hashes in the validation receipt.
#[derive(Default)]
struct GtkFrameClient {
    position: (u32, u32),
    non_axis_pending: bool,
    axes: (f64, f64),
    scrolls: Vec<(f64, f64)>,
    buttons: Vec<(u32, u32)>,
}

impl GtkFrameClient {
    fn receive(&mut self, events: &[(u32, u16, Vec<u8>)]) {
        for (id, op, body) in events {
            if *id != 13 {
                continue;
            }
            match op {
                2 => {
                    let position = (word(body, 1), word(body, 2));
                    if self.position != position {
                        self.non_axis_pending = true;
                        self.position = position;
                    }
                }
                3 => {
                    self.buttons.push((word(body, 2), word(body, 3)));
                    self.non_axis_pending = true;
                }
                4 => {
                    let value = word(body, 2) as i32 as f64 / 256.0;
                    match word(body, 1) {
                        0 => self.axes.1 += value,
                        1 => self.axes.0 += value,
                        axis => panic!("unexpected axis {axis}"),
                    }
                }
                5 => {
                    if self.non_axis_pending {
                        self.non_axis_pending = false;
                    } else if self.axes != (0.0, 0.0) {
                        self.scrolls.push(self.axes);
                        self.axes = (0.0, 0.0);
                    }
                }
                _ => {}
            }
        }
    }
}

fn pointer_events(events: &[(u32, u16, Vec<u8>)]) -> Vec<u16> {
    events
        .iter()
        .filter_map(|(id, op, _)| (*id == 13).then_some(*op))
        .collect()
}

#[test]
fn changed_scroll_position_reaches_gtk_client_without_another_input() {
    let mut desktop = Desktop::new("pointer-scroll-frames");
    desktop.map();
    desktop.send(7, 0, &[13]);
    desktop.events();
    let mut client = GtkFrameClient::default();

    desktop.host.pointer(0.25, 0.25, 0x110, true, 0.0);
    let press = desktop.events();
    client.receive(&press);
    assert_eq!(pointer_events(&press), [2, 3, 5]);

    desktop.host.scroll(1.5, 0.75, -40.0, 150.0);
    let changed = desktop.events();
    client.receive(&changed);
    assert_eq!(
        client.scrolls,
        [(-40.0, 150.0)],
        "GTK-style frame handling must receive this scroll before any future input"
    );
    assert_eq!(pointer_events(&changed), [2, 5, 6, 4, 4, 5]);
    assert!(changed
        .iter()
        .any(|(id, op, body)| *id == 13 && *op == 6 && word(body, 0) == 0));

    desktop.host.scroll(1.5, 0.75, 12.0, -60.0);
    let unchanged = desktop.events();
    client.receive(&unchanged);
    assert_eq!(client.scrolls, [(-40.0, 150.0), (12.0, -60.0)]);
    assert_eq!(pointer_events(&unchanged), [2, 5, 6, 4, 4, 5]);

    desktop.host.clear_input();
    let release = desktop.events();
    client.receive(&release);
    assert_eq!(pointer_events(&release), [2, 3, 5]);
    assert_eq!(client.buttons, [(0x110, 1), (0x110, 0)]);
    assert_eq!(client.scrolls, [(-40.0, 150.0), (12.0, -60.0)]);
    desktop.host.clear_input();
    assert!(pointer_events(&desktop.events()).is_empty());

    bind(&mut desktop.stream, &desktop.globals, "wl_seat", 14, 4);
    desktop.send(14, 0, &[15]);
    desktop.events();
    desktop.host.scroll(0.5, 0.5, -40.0, 150.0);
    let legacy = desktop.events();
    assert_eq!(
        legacy
            .iter()
            .filter_map(|(id, op, _)| (*id == 15).then_some(*op))
            .collect::<Vec<_>>(),
        [2, 4, 4],
        "pre-v5 pointers keep continuous axes without unsupported frame/source events"
    );
}
