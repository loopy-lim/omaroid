use crate::common::*;

pub struct Desktop {
    pub host: Host,
    pub stream: UnixStream,
    pub globals: HashMap<String, u32>,
    pub callback: u32,
}
impl Desktop {
    pub fn new(name: &str) -> Self {
        let pixels = Arc::new(Mutex::new(vec![0; 8]));
        Self::with_target(name, Box::new(Memory(pixels)))
    }
    pub fn with_target(name: &str, target: Box<dyn Target>) -> Self {
        let path =
            std::env::temp_dir().join(format!("loopy-desktop-{name}-{}.sock", std::process::id()));
        let host = Host::new(&path, target).unwrap();
        let stream = UnixStream::connect(path).unwrap();
        stream
            .set_read_timeout(Some(Duration::from_secs(1)))
            .unwrap();
        let mut desktop = Self {
            host,
            stream,
            globals: HashMap::new(),
            callback: 3,
        };
        desktop.send(1, 1, &[2]);
        for (id, op, body) in desktop.events() {
            if id == 2 && op == 0 {
                let len = word(&body, 1) as usize;
                desktop.globals.insert(
                    String::from_utf8(body[8..8 + len - 1].to_vec()).unwrap(),
                    word(&body, 0),
                );
            }
        }
        bind(&mut desktop.stream, &desktop.globals, "wl_compositor", 4, 4);
        bind(&mut desktop.stream, &desktop.globals, "wl_shm", 5, 1);
        bind(&mut desktop.stream, &desktop.globals, "xdg_wm_base", 6, 1);
        bind(&mut desktop.stream, &desktop.globals, "wl_seat", 7, 5);
        desktop.send(4, 0, &[8]);
        desktop.send(6, 2, &[9, 8]);
        desktop.send(9, 1, &[10]);
        desktop
    }
    pub fn send(&mut self, id: u32, op: u16, body: &[u32]) {
        request(&mut self.stream, id, op, &words(body));
    }
    pub fn events(&mut self) -> Vec<(u32, u16, Vec<u8>)> {
        self.send(1, 0, &[self.callback]);
        self.host.tick().unwrap();
        assert!(
            self.host.client_error().is_empty(),
            "{}",
            self.host.client_error()
        );
        let mut events = vec![];
        loop {
            let (id, op, body, _) = message_fd(&mut self.stream);
            if id == self.callback {
                break;
            }
            events.push((id, op, body));
        }
        assert!(
            self.host.client_error().is_empty(),
            "{}",
            self.host.client_error()
        );
        events
    }
    pub fn configure(&mut self) -> u32 {
        self.send(8, 6, &[]);
        let events = self.events();
        assert!(events
            .iter()
            .any(|(id, op, b)| *id == 10 && *op == 0 && (word(b, 0), word(b, 1)) == (2, 1)));
        events
            .iter()
            .find_map(|(id, op, b)| (*id == 9 && *op == 0).then(|| word(b, 0)))
            .expect("initial configure")
    }
    pub fn map(&mut self) -> u32 {
        let serial = self.configure();
        self.send(9, 4, &[serial]);
        let path = std::env::temp_dir().join(format!(
            "loopy-desktop-pixels-{}-{:?}",
            std::process::id(),
            thread::current().id()
        ));
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .create_new(true)
            .open(&path)
            .unwrap();
        std::fs::remove_file(path).unwrap();
        file.set_len(8).unwrap();
        file.write_all_at(&[10, 20, 30, 255, 40, 50, 60, 255], 0)
            .unwrap();
        send_fd(&self.stream, 5, 0, &words(&[11, 8]), file.as_raw_fd());
        self.send(11, 0, &[12, 0, 2, 1, 8, 1]);
        self.send(11, 1, &[]); // wlroots destroys the pool immediately after buffer creation.
        self.send(8, 1, &[12, 0, 0]);
        self.send(8, 6, &[]);
        let deadline = Instant::now() + Duration::from_secs(1);
        while self.host.frames() == 0 && Instant::now() < deadline {
            self.events();
            thread::sleep(Duration::from_millis(2));
        }
        assert_eq!(self.host.frames(), 1);
        serial
    }
}
