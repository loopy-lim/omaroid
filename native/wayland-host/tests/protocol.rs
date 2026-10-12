mod common;
use common::*;

#[test]
fn real_wire_configure_ack_shm_copy_release_and_frame() {
    let path = std::env::temp_dir().join(format!("loopy-wayland-test-{}.sock", std::process::id()));
    let pixels = Arc::new(Mutex::new(vec![0; 8]));
    let stop = Arc::new(AtomicBool::new(false));
    let mut host = Host::new(Path::new(&path), Box::new(Memory(pixels.clone()))).unwrap();
    let (input_sender, input_receiver) = mpsc::channel::<u8>();
    let clipboard = Arc::new(Mutex::new((String::new(), 0u64)));
    let clipboard_worker = clipboard.clone();
    let clipboard_error = Arc::new(Mutex::new(String::new()));
    let clipboard_error_worker = clipboard_error.clone();
    let stop_worker = stop.clone();
    let worker = thread::spawn(move || {
        while !stop_worker.load(Ordering::Relaxed) {
            for command in input_receiver.try_iter() {
                match command {
                    0 => {
                        host.key(42, true);
                        host.key(30, true);
                        host.pointer(0.5, 0.5, 0x110, true, 20.0);
                        host.pointer(0.5, 0.5, 0x110, true, 0.0);
                    }
                    1 => host.clear_input(),
                    2 => host.set_clipboard("Android 복사 😺".into()),
                    3 => host.set_clipboard("Linux 복사 🚀".into()),
                    _ => {}
                }
            }
            host.tick().unwrap();
            *clipboard_error_worker.lock().unwrap() = host.clipboard_error().into();
            *clipboard_worker.lock().unwrap() = (host.clipboard_text(), host.clipboard_revision());
            thread::sleep(Duration::from_millis(2));
        }
    });
    let mut stream = UnixStream::connect(&path).unwrap();
    stream
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    request(&mut stream, 1, 1, &words(&[2]));
    request(&mut stream, 1, 0, &words(&[3]));
    let mut globals = HashMap::new();
    loop {
        let (id, op, b) = message(&mut stream);
        if id == 3 {
            break;
        }
        if id == 2 && op == 0 {
            let len = word(&b, 1) as usize;
            globals.insert(
                String::from_utf8(b[8..8 + len - 1].to_vec()).unwrap(),
                word(&b, 0),
            );
        }
    }
    assert!(globals.contains_key("wl_compositor"));
    assert!(globals.contains_key("wl_shm"));
    assert!(globals.contains_key("xdg_wm_base"));
    assert!(globals.contains_key("wl_subcompositor"));
    assert!(globals.contains_key("wl_data_device_manager"));
    assert!(!globals.contains_key("zwp_linux_dmabuf_v1"));
    bind(&mut stream, &globals, "wl_compositor", 4, 4);
    bind(&mut stream, &globals, "wl_shm", 5, 1);
    bind(&mut stream, &globals, "xdg_wm_base", 6, 1);
    request(&mut stream, 4, 0, &words(&[7]));
    request(&mut stream, 6, 2, &words(&[8, 7]));
    request(&mut stream, 8, 1, &words(&[9]));
    request(&mut stream, 7, 6, &[]);
    let mut got_size = false;
    let serial = loop {
        let (id, op, b) = message(&mut stream);
        if id == 9 && op == 0 {
            assert_eq!((word(&b, 0), word(&b, 1)), (2, 1));
            assert_eq!(word(&b, 3), 4, "configured window must be activated");
            got_size = true;
        }
        if id == 8 && op == 0 {
            break word(&b, 0);
        }
    };
    assert!(got_size);
    request(&mut stream, 8, 4, &words(&[serial]));
    let shm_path = path.with_extension("pixels");
    let file = OpenOptions::new()
        .read(true)
        .write(true)
        .create_new(true)
        .open(&shm_path)
        .unwrap();
    std::fs::remove_file(shm_path).unwrap();
    file.set_len(512 * 1024 * 1024).unwrap();
    let offset = 128 * 1024 * 1024;
    file.write_all_at(&[3, 2, 1, 255, 6, 5, 4, 128, 9, 8, 7, 255], offset)
        .unwrap();
    send_fd(
        &stream,
        5,
        0,
        &words(&[10, 512 * 1024 * 1024]),
        file.as_raw_fd(),
    );
    request(&mut stream, 10, 0, &words(&[11, offset as u32, 2, 1, 8, 0]));
    request(&mut stream, 7, 1, &words(&[11, 0, 0]));
    request(&mut stream, 7, 3, &words(&[12]));
    request(&mut stream, 7, 6, &[]);
    let mut release = false;
    let mut frame = false;
    let deadline = Instant::now() + Duration::from_secs(2);
    while !(release && frame) && Instant::now() < deadline {
        let (id, op, _) = message(&mut stream);
        if id == 11 && op == 0 {
            release = true;
        }
        if id == 12 && op == 0 {
            frame = true;
        }
    }
    assert!(release && frame);
    assert_eq!(*pixels.lock().unwrap(), [1, 2, 3, 255, 4, 5, 6, 128]);
    bind(&mut stream, &globals, "wl_subcompositor", 13, 1);
    request(&mut stream, 4, 0, &words(&[14]));
    request(&mut stream, 13, 1, &words(&[15, 14, 7]));
    request(&mut stream, 15, 1, &words(&[1, 0]));
    request(
        &mut stream,
        10,
        0,
        &words(&[16, offset as u32 + 8, 1, 1, 4, 0]),
    );
    request(&mut stream, 14, 1, &words(&[16, 0, 0]));
    request(&mut stream, 14, 3, &words(&[17]));
    request(&mut stream, 14, 6, &[]);
    request(&mut stream, 7, 6, &[]);
    let mut duplicate_release = false;
    loop {
        let (id, op, _) = message(&mut stream);
        duplicate_release |= id == 11 && op == 0;
        if id == 17 && op == 0 {
            break;
        }
    }
    assert!(
        !duplicate_release,
        "unchanged parent buffer must not be released twice"
    );
    assert_eq!(*pixels.lock().unwrap(), [1, 2, 3, 255, 7, 8, 9, 255]);
    bind(&mut stream, &globals, "wl_data_device_manager", 18, 3);
    bind(&mut stream, &globals, "wl_seat", 19, 5);
    request(&mut stream, 18, 1, &words(&[20, 19]));
    input_sender.send(2).unwrap();
    let android_offer = loop {
        let (id, op, b) = message(&mut stream);
        if id == 20 && op == 5 && word(&b, 0) != 0 {
            break word(&b, 0);
        }
    };
    let (mut reader, writer) = UnixStream::pair().unwrap();
    reader
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    send_fd(
        &stream,
        android_offer,
        1,
        &string("text/plain;charset=utf-8"),
        writer.as_raw_fd(),
    );
    drop(writer);
    let mut text = String::new();
    reader.read_to_string(&mut text).unwrap();
    assert_eq!(text, "Android 복사 😺");
    assert_eq!(*clipboard.lock().unwrap(), ("Android 복사 😺".into(), 1));
    request(&mut stream, 18, 0, &words(&[21]));
    request(&mut stream, 21, 0, &string("text/plain;charset=utf-8"));
    // The xdg configure serial was never an input event and cannot authorize clipboard ownership.
    request(&mut stream, 20, 1, &words(&[21, serial]));
    request(&mut stream, 1, 0, &words(&[22]));
    let mut invalid_serial_sent_fd = false;
    loop {
        let (id, _, _, fd) = message_fd(&mut stream);
        invalid_serial_sent_fd |= fd.is_some();
        if id == 22 {
            break;
        }
    }
    assert!(
        !invalid_serial_sent_fd,
        "configure serial must not grant clipboard selection"
    );
    // Keyboard enter supplies foot's initial OSC52 serial, even before a key is pressed.
    request(&mut stream, 19, 1, &words(&[23]));
    let mut input_serial = loop {
        let (id, op, b, _) = message_fd(&mut stream);
        if id == 23 && op == 1 {
            break word(&b, 0);
        }
    };
    request(&mut stream, 20, 1, &words(&[21, input_serial]));
    let mut received_fd = None;
    let mut guest_offer = 0;
    loop {
        let (id, op, b, fd) = message_fd(&mut stream);
        if fd.is_some() {
            received_fd = fd;
        }
        if id == 20 && op == 5 {
            guest_offer = word(&b, 0);
        }
        if id == 21 && op == 1 {
            assert!(b.windows(10).any(|v| v == b"text/plain"));
            break;
        }
    }
    let mut guest_writer = received_fd.expect("guest selection must provide a write fd");
    guest_writer.write_all("Linux 복사 🚀".as_bytes()).unwrap();
    drop(guest_writer);
    let deadline = Instant::now() + Duration::from_secs(2);
    while clipboard.lock().unwrap().1 < 2 && Instant::now() < deadline {
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(*clipboard.lock().unwrap(), ("Linux 복사 🚀".into(), 2));
    assert_ne!(guest_offer, 0);
    let (mut stalled_reader, stalled_writer) = UnixStream::pair().unwrap();
    stalled_reader
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    send_fd(
        &stream,
        guest_offer,
        1,
        &string("text/plain;charset=utf-8"),
        stalled_writer.as_raw_fd(),
    );
    drop(stalled_writer);
    let mut forwarded_fd = None;
    loop {
        let (id, op, _, fd) = message_fd(&mut stream);
        if fd.is_some() {
            forwarded_fd = fd;
        }
        if id == 21 && op == 1 {
            break;
        }
    }
    thread::sleep(Duration::from_millis(550));
    assert!(
        forwarded_fd.unwrap().write_all(b"late").is_err(),
        "guest offer receive must expire stalled source FDs"
    );
    let mut stalled_text = String::new();
    stalled_reader.read_to_string(&mut stalled_text).unwrap();
    assert!(stalled_text.is_empty());
    input_sender.send(3).unwrap();
    thread::sleep(Duration::from_millis(20));
    assert_eq!(
        *clipboard.lock().unwrap(),
        ("Linux 복사 🚀".into(), 2),
        "same text must not create a new revision"
    );
    request(&mut stream, 19, 0, &words(&[22]));
    request(&mut stream, 1, 0, &words(&[24]));
    loop {
        let (id, _, _) = message(&mut stream);
        if id == 24 {
            break;
        }
    }
    input_sender.send(0).unwrap();
    input_sender.send(1).unwrap();
    let mut shift = false;
    let mut a = false;
    let mut shift_mod = false;
    let mut click = false;
    let mut release_key = false;
    let mut release_button = false;
    let mut button_presses = 0;
    while !(shift && a && shift_mod && click && release_key && release_button) {
        let (id, op, b) = message(&mut stream);
        if id == 23 && op == 3 {
            input_serial = word(&b, 0);
            let key = word(&b, 2);
            let state = word(&b, 3);
            shift |= key == 42 && state == 1;
            a |= key == 30 && state == 1;
            release_key |= key == 30 && state == 0;
        }
        if id == 23 && op == 4 {
            shift_mod |= word(&b, 1) == 1;
        }
        if id == 22 && op == 3 {
            click |= word(&b, 2) == 0x110 && word(&b, 3) == 1;
            button_presses += usize::from(word(&b, 2) == 0x110 && word(&b, 3) == 1);
            release_button |= word(&b, 2) == 0x110 && word(&b, 3) == 0;
        }
    }
    assert_eq!(
        button_presses, 1,
        "duplicate physical button events must not repeat presses"
    );
    request(&mut stream, 18, 0, &words(&[25]));
    request(&mut stream, 25, 0, &string("text/plain;charset=utf-8"));
    request(&mut stream, 20, 1, &words(&[25, input_serial]));
    let mut stalled = None;
    loop {
        let (id, op, _, fd) = message_fd(&mut stream);
        if fd.is_some() {
            stalled = fd
        }
        if id == 25 && op == 1 {
            break;
        }
    }
    thread::sleep(Duration::from_millis(550));
    assert_eq!(*clipboard.lock().unwrap(), ("Linux 복사 🚀".into(), 2));
    assert_eq!(*clipboard_error.lock().unwrap(), "clipboard read timeout");
    assert!(stalled.unwrap().write_all(b"late").is_err());
    request(&mut stream, 18, 0, &words(&[26]));
    request(&mut stream, 26, 0, &string("text/plain;charset=utf-8"));
    request(&mut stream, 20, 1, &words(&[26, input_serial]));
    let mut oversized = None;
    loop {
        let (id, op, _, fd) = message_fd(&mut stream);
        if fd.is_some() {
            oversized = fd
        }
        if id == 26 && op == 1 {
            break;
        }
    }
    let _ = oversized.unwrap().write_all(&vec![b'x'; 65537]);
    let deadline = Instant::now() + Duration::from_secs(2);
    while clipboard_error.lock().unwrap().as_str() != "text exceeds 64KiB"
        && Instant::now() < deadline
    {
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(*clipboard_error.lock().unwrap(), "text exceeds 64KiB");
    assert_eq!(*clipboard.lock().unwrap(), ("Linux 복사 🚀".into(), 2));
    request(&mut stream, 18, 0, &words(&[27]));
    request(&mut stream, 27, 0, &string("text/plain;charset=utf-8"));
    request(&mut stream, 20, 1, &words(&[27, input_serial]));
    let mut invalid = None;
    loop {
        let (id, op, _, fd) = message_fd(&mut stream);
        if fd.is_some() {
            invalid = fd
        }
        if id == 27 && op == 1 {
            break;
        }
    }
    let mut invalid = invalid.unwrap();
    invalid.write_all(&[0xff]).unwrap();
    drop(invalid);
    let deadline = Instant::now() + Duration::from_secs(2);
    while clipboard_error.lock().unwrap().as_str() != "selection is not UTF-8"
        && Instant::now() < deadline
    {
        thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(*clipboard_error.lock().unwrap(), "selection is not UTF-8");
    assert_eq!(*clipboard.lock().unwrap(), ("Linux 복사 🚀".into(), 2));
    stop.store(true, Ordering::Relaxed);
    worker.join().unwrap();
    assert!(!path.exists());
}
