#[allow(dead_code, unused_imports)]
mod common;
#[allow(dead_code)]
#[path = "common/desktop.rs"]
mod desktop;
use common::*;
use desktop::Desktop;
use std::ffi::{c_void, CString};
use std::io::{Seek, SeekFrom};
// JNI owns one Host at a time; these independent test Hosts share its keymap directory.
static KEYBOARDS: Mutex<()> = Mutex::new(());

fn modifiers(events: &[(u32, u16, Vec<u8>)]) -> Vec<(u32, u32)> {
    events
        .iter()
        .filter_map(|(id, op, body)| {
            (*id == 13 && *op == 4).then(|| (word(body, 1), word(body, 3)))
        })
        .collect()
}

#[test]
fn numlock_wire_state_toggles_once_and_survives_input_release_and_rebind() {
    let _single_host = KEYBOARDS.lock().unwrap();
    let mut desktop = Desktop::new("numlock-wire");
    desktop.map();
    desktop.send(7, 1, &[13]);
    assert_eq!(modifiers(&desktop.events()), [(0, 0)]);
    for (key, down, depressed, locked) in [
        (69, true, 0, 16),
        (69, false, 0, 16),
        (42, true, 1, 16),
        (58, true, 1, 18),
        (58, false, 1, 18),
        (42, false, 0, 18),
    ] {
        desktop.host.key(key, down);
        assert_eq!(modifiers(&desktop.events()), [(depressed, locked)]);
    }
    desktop.host.key(69, true);
    assert_eq!(modifiers(&desktop.events()), [(0, 2)]);
    desktop.host.key(69, true);
    assert!(
        modifiers(&desktop.events()).is_empty(),
        "repeated DOWN toggled NumLock"
    );
    desktop.host.clear_input();
    assert_eq!(
        modifiers(&desktop.events()),
        [(0, 2)],
        "release changed locked modifiers"
    );
    desktop.host.key(69, true);
    desktop.host.key(69, false);
    desktop.events();
    desktop.send(7, 1, &[14]);
    assert!(
        desktop
            .events()
            .iter()
            .any(|(id, op, b)| *id == 14 && *op == 4 && word(b, 3) == 18),
        "new keyboard did not receive the existing NumLock and Caps lock"
    );
}

struct Xkb {
    library: *mut c_void,
    context: *mut c_void,
    keymap: *mut c_void,
    state: *mut c_void,
    mask: unsafe extern "C" fn(*mut c_void, u32, u32, u32, u32, u32, u32) -> u32,
    sym: unsafe extern "C" fn(*mut c_void, u32) -> u32,
    repeats: unsafe extern "C" fn(*mut c_void, u32) -> i32,
}
impl Xkb {
    fn new(text: &[u8]) -> Self {
        let configured = std::env::var("LOOPY_TEST_XKBCOMMON").ok();
        let local = Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../build/host-xkb/out/libxkbcommon.0.dylib");
        let candidates = [
            configured.unwrap_or_default(),
            local.to_string_lossy().into_owned(),
            "libxkbcommon.so.0".into(),
            "/opt/homebrew/lib/libxkbcommon.0.dylib".into(),
        ];
        let library = candidates
            .iter()
            .filter(|s| !s.is_empty())
            .find_map(|path| {
                let path = CString::new(path.as_str()).unwrap();
                let handle =
                    unsafe { libc::dlopen(path.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL) };
                (!handle.is_null()).then_some(handle)
            })
            .expect("real libxkbcommon required; set LOOPY_TEST_XKBCOMMON to its library path");
        macro_rules! function {
            ($name:literal, $ty:ty) => {{
                let address = libc::dlsym(library, concat!($name, "\0").as_ptr().cast());
                assert!(!address.is_null(), "missing xkbcommon function {}", $name);
                std::mem::transmute::<*mut c_void, $ty>(address)
            }};
        }
        unsafe {
            // The received map is self-contained; do not require host layout files.
            let context = function!("xkb_context_new", unsafe extern "C" fn(u32) -> *mut c_void)(1);
            assert!(!context.is_null());
            let create = function!(
                "xkb_keymap_new_from_string",
                unsafe extern "C" fn(*mut c_void, *const i8, u32, u32) -> *mut c_void
            );
            let keymap = create(context, text.as_ptr().cast(), 1, 0);
            assert!(!keymap.is_null(), "Wayland keymap FD is not valid XKB");
            let state = function!(
                "xkb_state_new",
                unsafe extern "C" fn(*mut c_void) -> *mut c_void
            )(keymap);
            assert!(!state.is_null());
            Self {
                library,
                context,
                keymap,
                state,
                mask: function!(
                    "xkb_state_update_mask",
                    unsafe extern "C" fn(*mut c_void, u32, u32, u32, u32, u32, u32) -> u32
                ),
                sym: function!(
                    "xkb_state_key_get_one_sym",
                    unsafe extern "C" fn(*mut c_void, u32) -> u32
                ),
                repeats: function!(
                    "xkb_keymap_key_repeats",
                    unsafe extern "C" fn(*mut c_void, u32) -> i32
                ),
            }
        }
    }
    fn symbol(&self, evdev: u32, depressed: u32, locked: u32) -> u32 {
        unsafe {
            (self.mask)(self.state, depressed, 0, locked, 0, 0, 0);
            (self.sym)(self.state, evdev + 8)
        }
    }
}
impl Drop for Xkb {
    fn drop(&mut self) {
        unsafe {
            for (name, object) in [
                ("xkb_state_unref", self.state),
                ("xkb_keymap_unref", self.keymap),
                ("xkb_context_unref", self.context),
            ] {
                let name = CString::new(name).unwrap();
                let release = std::mem::transmute::<*mut c_void, unsafe extern "C" fn(*mut c_void)>(
                    libc::dlsym(self.library, name.as_ptr()),
                );
                release(object);
            }
            libc::dlclose(self.library);
        }
    }
}

fn delivered_keymap(desktop: &mut Desktop) -> Vec<u8> {
    desktop.send(7, 1, &[13]);
    desktop.send(1, 0, &[desktop.callback]);
    desktop.host.tick().unwrap();
    assert!(
        desktop.host.client_error().is_empty(),
        "{}",
        desktop.host.client_error()
    );
    let mut result = None;
    loop {
        let (id, op, body, fd) = message_fd(&mut desktop.stream);
        if id == 13 && op == 0 {
            assert_eq!(word(&body, 0), 1);
            let mut file = fd.expect("keymap must be delivered through an FD");
            file.seek(SeekFrom::Start(0)).unwrap();
            let mut bytes = vec![];
            file.read_to_end(&mut bytes).unwrap();
            assert_eq!(bytes.len(), word(&body, 1) as usize);
            assert_eq!(bytes.last(), Some(&0));
            result = Some(bytes);
        }
        if id == desktop.callback {
            break;
        }
    }
    result.expect("keyboard did not deliver its XKB keymap")
}

#[test]
fn actual_wayland_keymap_resolves_keypad_numbers_navigation_and_operators() {
    let _single_host = KEYBOARDS.lock().unwrap();
    let mut desktop = Desktop::new("keypad-xkb");
    desktop.map();
    let xkb = Xkb::new(&delivered_keymap(&mut desktop));
    // xkeyboard-config 2.43 pc keypad: NumLock selects digits, Shift cancels it.
    for (evdev, navigation, digit) in [
        (82, 0xff9e, 0xffb0),
        (79, 0xff9c, 0xffb1),
        (80, 0xff99, 0xffb2),
        (81, 0xff9b, 0xffb3),
        (75, 0xff96, 0xffb4),
        (76, 0xff9d, 0xffb5),
        (77, 0xff98, 0xffb6),
        (71, 0xff95, 0xffb7),
        (72, 0xff97, 0xffb8),
        (73, 0xff9a, 0xffb9),
        (83, 0xff9f, 0xffae),
    ] {
        for (shift, num, wanted) in [
            (0, 0, navigation),
            (0, 16, digit),
            (1, 16, navigation),
            (1, 0, navigation),
        ] {
            assert_eq!(
                xkb.symbol(evdev, shift, num),
                wanted,
                "evdev {evdev}, depressed {shift}, locked {num}"
            );
        }
    }
    for (evdev, wanted) in [
        (55, 0xffaa),
        (74, 0xffad),
        (78, 0xffab),
        (98, 0xffaf),
        (96, 0xff8d),
        (117, 0xffbd),
        (121, 0xffac),
        (69, 0xff7f),
    ] {
        for (shift, num) in [(0, 0), (0, 16), (1, 16), (1, 0)] {
            assert_eq!(
                xkb.symbol(evdev, shift, num),
                wanted,
                "keypad operator {evdev}"
            );
        }
    }
    assert_eq!(
        unsafe { (xkb.repeats)(xkb.keymap, 77) },
        0,
        "NumLock must not repeat"
    );
}

#[test]
fn five_mouse_buttons_keep_wire_press_release_balance() {
    let mut desktop = Desktop::new("five-buttons");
    desktop.map();
    desktop.send(7, 0, &[13]);
    desktop.events();
    for button in 272..=276 {
        desktop.host.pointer(1.0, 0.0, button, true, 0.0);
    }
    desktop.host.pointer(1.0, 0.0, 275, true, 0.0);
    desktop.host.pointer(1.0, 0.0, 276, false, 0.0);
    desktop.host.clear_input();
    desktop.host.clear_input();
    let buttons: Vec<_> = desktop
        .events()
        .iter()
        .filter_map(|(id, op, b)| (*id == 13 && *op == 3).then(|| (word(b, 2), word(b, 3))))
        .collect();
    assert_eq!(
        buttons,
        [
            (272, 1),
            (273, 1),
            (274, 1),
            (275, 1),
            (276, 1),
            (276, 0),
            (272, 0),
            (273, 0),
            (274, 0),
            (275, 0)
        ]
    );
}
