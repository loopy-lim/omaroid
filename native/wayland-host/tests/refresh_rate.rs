#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;
use loopy_wayland::display_target::DisplayTarget;

#[test]
fn actual_surface_refresh_is_advertised_and_stale_attachments_cannot_change_it() {
    let (target, control) = DisplayTarget::headless(2, 1).unwrap();
    let token = control
        .attach(Box::new(Memory(Arc::new(Mutex::new(vec![0; 8])))))
        .unwrap();
    let mut desktop = Desktop::with_target("refresh-change", Box::new(target));
    bind(&mut desktop.stream, &desktop.globals, "wl_output", 11, 2);
    let initial = desktop.events();
    assert!(initial
        .iter()
        .any(|(id, op, b)| *id == 11 && *op == 1 && word(b, 3) == 60000));
    assert!(control.refresh_rate(token, 144000));
    let updated = desktop.events();
    assert!(updated
        .iter()
        .any(|(id, op, b)| *id == 11 && *op == 1 && word(b, 3) == 144000));
    assert!(!control.refresh_rate(token.wrapping_add(1), 60000));
    assert!(!control.refresh_rate(token, 0));
    assert!(!control.refresh_rate(token, 999999));
    assert!(control.detach(token));
    assert!(!control.refresh_rate(token, 60000));
}
