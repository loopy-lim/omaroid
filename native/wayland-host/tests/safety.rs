use loopy_wayland::safety::{guard, lock};
use std::sync::Mutex;

#[test]
fn panics_return_an_error_instead_of_crossing_the_native_boundary() {
    assert!(guard(|| panic!("injected worker failure")).is_err());
    assert_eq!(guard(|| 7), Ok(7));
}
#[test]
fn poisoned_state_can_be_read_by_the_next_native_call() {
    let state = Mutex::new(7);
    let _ = std::panic::catch_unwind(|| {
        let _held = state.lock().unwrap();
        panic!("injected failure");
    });
    assert_eq!(*lock(&state), 7);
    *lock(&state) = 8;
    assert_eq!(*lock(&state), 8);
}
