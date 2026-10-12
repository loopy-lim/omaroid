use std::{
    sync::{Condvar, Mutex},
    time::Duration,
};
use wayland_server::backend::ClientId;

// Android can dispatch a complete keyboard batch before one EGL frame returns.
// Reserve at most 160 KiB of event payload; larger floods still release held input.
pub const DESKTOP_INPUT_CAPACITY: usize = 4096;

#[derive(Debug, PartialEq)]
pub enum Event {
    Key(u32, bool),
    Pointer(f64, f64, u32, bool, f64),
    Scroll(f64, f64, f64, f64),
}
impl Event {
    fn pure_motion(&self) -> bool {
        matches!(self, Self::Pointer(_, _, 0, false, scroll) if *scroll == 0.0)
    }
}
#[derive(Default)]
pub struct Batch {
    pub events: Vec<Event>,
    pub reset: bool,
}
/// Aggregate delivery boundaries only: no keys, coordinates or typed text.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Counters {
    pub offered: u64,
    pub drained: u64,
    pub dropped: u64,
    pub coalesced: u64,
    pub overflows: u64,
    pub resets: u64,
    pub peak: usize,
}
#[derive(Default)]
enum ClientScope {
    #[default]
    Unscoped,
    Waiting,
    Focused(ClientId),
}
#[derive(Default)]
struct Pending {
    batch: Batch,
    counts: Counters,
    attachment: Option<u64>,
    client: ClientScope,
}
impl Pending {
    fn reset(&mut self) {
        self.counts.dropped = self
            .counts
            .dropped
            .saturating_add(self.batch.events.len() as u64);
        self.counts.resets = self.counts.resets.saturating_add(1);
        self.batch.events.clear();
        self.batch.reset = true;
    }
    fn attachment(&mut self, token: u64) {
        if self.attachment == Some(token) {
            return;
        }
        if self.attachment.is_some() || !self.batch.events.is_empty() {
            self.reset();
        }
        self.attachment = Some(token);
    }
    fn push(&mut self, event: Event, capacity: usize) {
        self.counts.offered = self.counts.offered.saturating_add(1);
        // JNI coordinates are absolute. Keys, buttons and scroll remain barriers.
        if event.pure_motion() && self.batch.events.last().is_some_and(Event::pure_motion) {
            *self.batch.events.last_mut().unwrap() = event;
            self.counts.coalesced = self.counts.coalesced.saturating_add(1);
        } else if self.batch.events.len() >= capacity {
            // A lost release invalidates the entire older input generation.
            self.counts.dropped = self
                .counts
                .dropped
                .saturating_add(self.batch.events.len() as u64 + 1);
            self.counts.overflows = self.counts.overflows.saturating_add(1);
            self.batch.events.clear();
            self.batch.reset = true;
        } else {
            self.batch.events.push(event);
            self.counts.peak = self.counts.peak.max(self.batch.events.len());
        }
    }
    fn take(&mut self) -> Batch {
        let batch = std::mem::take(&mut self.batch);
        self.counts.drained = self
            .counts
            .drained
            .saturating_add(batch.events.len() as u64);
        batch
    }
}
pub struct Inbox {
    capacity: usize,
    pending: Mutex<Pending>,
    ready: Condvar,
}
impl Inbox {
    pub fn new(capacity: usize) -> Self {
        Self {
            capacity,
            pending: Mutex::new(Pending::default()),
            ready: Condvar::new(),
        }
    }
    pub fn push(&self, event: Event) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        pending.push(event, self.capacity);
        self.ready.notify_one();
    }
    /// Read only an atomic attachment token here, while queue mutation is locked.
    /// Recovery/reattach cannot let a stale token snapshot discard successor input.
    pub fn push_attached(&self, event: Event, current_token: impl FnOnce() -> u64) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        if matches!(pending.client, ClientScope::Waiting) {
            return;
        }
        let token = current_token();
        if token == 0 {
            return;
        }
        pending.attachment(token);
        pending.push(event, self.capacity);
        self.ready.notify_one();
    }
    pub fn take_attached(&self, current_token: impl FnOnce() -> u64) -> Batch {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        pending.attachment(current_token());
        pending.take()
    }
    pub fn wait(&self, duration: Duration) {
        let pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        let _ = self.ready.wait_timeout_while(pending, duration, |p| {
            p.batch.events.is_empty() && !p.batch.reset
        });
    }
    pub fn take(&self) -> Batch {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        pending.take()
    }
    pub fn metrics(&self) -> (Counters, usize) {
        let pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        (pending.counts, pending.batch.events.len())
    }
    pub fn reset(&self) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        pending.reset();
        self.ready.notify_one();
    }
    pub(crate) fn require_client(&self) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        if !pending.batch.events.is_empty() {
            pending.reset();
        }
        pending.client = ClientScope::Waiting;
    }
    pub(crate) fn focus_client(&self, client: ClientId) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        if matches!(&pending.client, ClientScope::Focused(owner) if *owner == client) {
            return;
        }
        if matches!(pending.client, ClientScope::Focused(_)) || !pending.batch.events.is_empty() {
            pending.reset();
            self.ready.notify_one();
        }
        pending.client = ClientScope::Focused(client);
    }
    pub(crate) fn client_disconnected(&self, client: ClientId) {
        let mut pending = self.pending.lock().unwrap_or_else(|e| e.into_inner());
        if matches!(&pending.client, ClientScope::Focused(owner) if *owner == client) {
            pending.reset();
            pending.client = ClientScope::Waiting;
            self.ready.notify_one();
        }
    }
}
