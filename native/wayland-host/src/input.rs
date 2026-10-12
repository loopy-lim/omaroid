use crate::state::State;
use std::{fs::OpenOptions, io::Write, os::fd::AsFd};
use wayland_server::{
    protocol::{wl_keyboard, wl_pointer, wl_seat, wl_surface::WlSurface},
    Client, DataInit, Dispatch, DisplayHandle, GlobalDispatch, New, Resource,
};
impl State {
    fn mods(&self) -> u32 {
        let down = |a, b| self.pressed.contains(&a) || self.pressed.contains(&b);
        (down(42, 54) as u32)
            | ((down(29, 97) as u32) << 2)
            | ((down(56, 100) as u32) << 3)
            | ((down(125, 126) as u32) << 6)
    }
    fn locked_mods(&self) -> u32 {
        // The delivered XKB map binds Caps to Lock and NumLock to Mod2.
        (if self.caps { 2 } else { 0 }) | (if self.numlock { 16 } else { 0 })
    }
    pub fn focus_surface(&mut self, surface: &WlSurface) {
        if self.focus.as_ref() == Some(surface) {
            return;
        }
        self.clear_focus();
        self.focus = Some(surface.clone());
        if let Some((queue, client)) = self.input_queue.as_ref().zip(surface.client()) {
            queue.focus_client(client.id());
        }
        let serial = self.input_serial();
        for keyboard in &self.keyboards {
            if keyboard.client().map(|c| c.id()) == surface.client().map(|c| c.id()) {
                keyboard.enter(serial, surface, vec![]);
                keyboard.modifiers(serial, self.mods(), 0, self.locked_mods(), 0);
            }
        }
        for pointer in &self.pointers {
            if pointer.client().map(|c| c.id()) == surface.client().map(|c| c.id()) {
                *pointer
                    .data::<crate::cursor::PointerData>()
                    .unwrap()
                    .lock()
                    .unwrap() = Some(serial);
                pointer.enter(
                    serial,
                    surface,
                    self.pointer_position.0 as f64,
                    self.pointer_position.1 as f64,
                );
                if pointer.version() >= 5 {
                    pointer.frame();
                }
            }
        }
    }
    pub fn clear_focus(&mut self) {
        self.clear_input();
        self.hide_cursor();
        for pointer in &self.pointers {
            *pointer
                .data::<crate::cursor::PointerData>()
                .unwrap()
                .lock()
                .unwrap() = None;
        }
        self.input_serials.clear();
        if let Some(surface) = self.focus.take() {
            let serial = self.serial();
            for keyboard in &self.keyboards {
                if keyboard.is_alive()
                    && keyboard.client().map(|c| c.id()) == surface.client().map(|c| c.id())
                {
                    keyboard.leave(serial, &surface);
                }
            }
            for pointer in &self.pointers {
                if pointer.is_alive()
                    && pointer.client().map(|c| c.id()) == surface.client().map(|c| c.id())
                {
                    pointer.leave(serial, &surface);
                    if pointer.version() >= 5 {
                        pointer.frame();
                    }
                }
            }
        }
    }
    pub fn clear_input(&mut self) {
        let keys = self.pressed.clone();
        for key in keys {
            self.key(key, false)
        }
        let buttons = self.buttons.clone();
        for button in buttons {
            self.pointer(0.0, 0.0, button, false, 0.0);
        }
    }
    pub fn key(&mut self, key: u32, pressed: bool) {
        if key > 247 {
            return;
        }
        let changed = if pressed {
            self.pressed.insert(key)
        } else {
            self.pressed.remove(&key)
        };
        if !changed {
            return;
        }
        if key == 58 && pressed {
            self.caps = !self.caps
        }
        if key == 69 && pressed {
            self.numlock = !self.numlock
        }
        let serial = self.input_serial();
        let time = self.time();
        if let Some(surface) = &self.focus {
            for keyboard in &self.keyboards {
                if keyboard.is_alive()
                    && keyboard.client().map(|c| c.id()) == surface.client().map(|c| c.id())
                {
                    keyboard.key(
                        serial,
                        time,
                        key,
                        if pressed {
                            wl_keyboard::KeyState::Pressed
                        } else {
                            wl_keyboard::KeyState::Released
                        },
                    );
                    keyboard.modifiers(serial, self.mods(), 0, self.locked_mods(), 0);
                }
            }
        }
    }
    pub fn pointer(&mut self, x: f64, y: f64, button: u32, pressed: bool, scroll: f64) {
        self.pointer_axes(x, y, button, pressed, 0.0, scroll);
    }
    pub fn scroll(&mut self, x: f64, y: f64, horizontal: f64, vertical: f64) {
        self.pointer_axes(x, y, 0, false, horizontal, vertical);
    }
    fn pointer_axes(
        &mut self,
        x: f64,
        y: f64,
        button: u32,
        pressed: bool,
        horizontal: f64,
        vertical: f64,
    ) {
        if !x.is_finite() || !y.is_finite() || !horizontal.is_finite() || !vertical.is_finite() {
            return;
        }
        self.move_cursor(x, y);
        let button_changed = if (0x110..=0x117).contains(&button) {
            if pressed {
                self.buttons.insert(button)
            } else {
                self.buttons.remove(&button)
            }
        } else {
            false
        };
        let serial = if button_changed {
            self.input_serial()
        } else {
            self.serial()
        };
        let time = self.time();
        if let Some(surface) = &self.focus {
            for pointer in &self.pointers {
                if pointer.is_alive()
                    && pointer.client().map(|c| c.id()) == surface.client().map(|c| c.id())
                {
                    pointer.motion(
                        time,
                        x.max(0.0).min(self.width as f64),
                        y.max(0.0).min(self.height as f64),
                    );
                    if button_changed {
                        pointer.button(
                            serial,
                            time,
                            button,
                            if pressed {
                                wl_pointer::ButtonState::Pressed
                            } else {
                                wl_pointer::ButtonState::Released
                            },
                        );
                    }
                    if horizontal != 0.0 || vertical != 0.0 {
                        if pointer.version() >= 5 {
                            // GTK consumes a pending motion/button instead of axes
                            // at frame. Finish pointer changes before the scroll.
                            pointer.frame();
                            pointer.axis_source(wl_pointer::AxisSource::Wheel);
                        }
                        for (axis, value) in [
                            (wl_pointer::Axis::HorizontalScroll, horizontal),
                            (wl_pointer::Axis::VerticalScroll, vertical),
                        ] {
                            if value != 0.0 {
                                pointer.axis(time, axis, value.clamp(-1200.0, 1200.0));
                            }
                        }
                    }
                    if pointer.version() >= 5 {
                        pointer.frame();
                    }
                }
            }
        }
    }
}
impl GlobalDispatch<wl_seat::WlSeat, ()> for State {
    fn bind(
        state: &mut Self,
        handle: &DisplayHandle,
        client: &Client,
        new: New<wl_seat::WlSeat>,
        _: &(),
        init: &mut DataInit<'_, Self>,
    ) {
        let seat = init.init(new, ());
        if !state.allow_request(client, handle, &seat) {
            return;
        }
        seat.capabilities(wl_seat::Capability::Keyboard | wl_seat::Capability::Pointer);
        if seat.version() >= 2 {
            seat.name("loopy-seat".into());
        }
    }
}
impl Dispatch<wl_seat::WlSeat, ()> for State {
    fn request(
        state: &mut Self,
        client: &Client,
        seat: &wl_seat::WlSeat,
        request: wl_seat::Request,
        _: &(),
        handle: &DisplayHandle,
        init: &mut DataInit<'_, Self>,
    ) {
        if !state.allow_request(client, handle, seat) {
            return;
        }
        match request {
            wl_seat::Request::GetKeyboard { id } => {
                state.keyboards.retain(Resource::is_alive);
                if state.keyboards.len() >= crate::limits::INPUT_OBJECTS {
                    seat.post_error(0u32, "keyboard object limit");
                    return;
                }
                let key = init.init(id, ());
                let serial = state.serial();
                let path = state.keymap_dir.join(format!(
                    "loopy-keymap-{}-{}",
                    std::process::id(),
                    serial
                ));
                match OpenOptions::new()
                    .read(true)
                    .write(true)
                    .create_new(true)
                    .open(&path)
                {
                    Ok(mut file) => {
                        let _ = std::fs::remove_file(&path);
                        let bytes = concat!(include_str!("keymap.xkb"), "\0").as_bytes();
                        if file.write_all(bytes).is_ok() {
                            key.keymap(
                                wl_keyboard::KeymapFormat::XkbV1,
                                file.as_fd(),
                                bytes.len() as u32,
                            );
                        } else {
                            key.post_error(0u32, "keymap write failed");
                            return;
                        }
                    }
                    Err(e) => {
                        key.post_error(0u32, format!("keymap file: {e}"));
                        return;
                    }
                }
                if key.version() >= 4 {
                    key.repeat_info(25, 400);
                }
                if let Some(surface) = state
                    .focus
                    .clone()
                    .filter(|s| s.client().map(|c| c.id()) == key.client().map(|c| c.id()))
                {
                    let serial = state.input_serial();
                    key.enter(serial, &surface, vec![]);
                    key.modifiers(serial, state.mods(), 0, state.locked_mods(), 0);
                }
                state.keyboards.push(key);
            }
            wl_seat::Request::GetPointer { id } => {
                state.pointers.retain(Resource::is_alive);
                if state.pointers.len() >= crate::limits::INPUT_OBJECTS {
                    seat.post_error(0u32, "pointer object limit");
                    return;
                }
                let pointer = init.init(id, crate::cursor::PointerData::new(None));
                if let Some(surface) = state
                    .focus
                    .clone()
                    .filter(|s| s.client().map(|c| c.id()) == pointer.client().map(|c| c.id()))
                {
                    let serial = state.input_serial();
                    *pointer
                        .data::<crate::cursor::PointerData>()
                        .unwrap()
                        .lock()
                        .unwrap() = Some(serial);
                    pointer.enter(
                        serial,
                        &surface,
                        state.pointer_position.0 as f64,
                        state.pointer_position.1 as f64,
                    );
                    if pointer.version() >= 5 {
                        pointer.frame();
                    }
                }
                state.pointers.push(pointer);
            }
            wl_seat::Request::GetTouch { .. } => {
                seat.post_error(0u32, "touch capability unavailable");
            }
            _ => {}
        }
    }
}
impl Dispatch<wl_keyboard::WlKeyboard, ()> for State {
    fn request(
        _: &mut Self,
        _: &Client,
        _: &wl_keyboard::WlKeyboard,
        _: wl_keyboard::Request,
        _: &(),
        _: &DisplayHandle,
        _: &mut DataInit<'_, Self>,
    ) {
    }
}
