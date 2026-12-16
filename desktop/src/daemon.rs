//! The daemon: finds the earbuds through BlueZ, holds one GAIA RFCOMM link
//! while they are connected for audio, polls mode and battery, and serves the
//! local socket.
//!
//! One worker task owns all Bluetooth state and sends one request at a time.
//! Socket clients read a published [`Status`] snapshot, so `status` never waits
//! on the earbuds; commands go to the worker and are answered once written.
//!
//! The earbuds serve one control connection at a time. The daemon connects
//! automatically only at startup and when the earbuds connect for audio. A
//! failed connect or a lost link is not retried, so it never fights the
//! official app or another device for the channel; `reconnect`, `set` or
//! `cycle` try again.

use std::collections::VecDeque;
use std::os::unix::fs::PermissionsExt;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use anyhow::{Context, Result, bail};
use bluer::rfcomm::{Profile, ProfileHandle, ReqError, Role, Stream};
use bluer::{
    Adapter, AdapterEvent, AdapterProperty, Address, Device, DeviceEvent, DeviceProperty, Session,
    Uuid,
};
use futures::StreamExt;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{UnixListener, UnixStream};
use tokio::sync::{mpsc, oneshot, watch};
use tokio::task::JoinHandle;

use crate::ipc::{self, BatteryInfo, DeviceInfo, Reply, Request, State, Status};
use crate::protocol::{self, Mode, Packet};
use crate::tracker::ModeTracker;

const SPP_UUID: Uuid = Uuid::from_u128(0x00001101_0000_1000_8000_00805f9b34fb);
const DEVICE_NAME: &str = "Space Travel 2";

/// The first reply after an idle gap took up to 740 ms on Android.
const REPLY_TIMEOUT_MS: u64 = 2_000;
const WRITE_TIMEOUT: Duration = Duration::from_secs(3);
const WRITE_GAP_MS: u64 = 100;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(6);
/// Lets the audio profiles settle before the control channel opens.
const AUTO_CONNECT_DELAY_MS: u64 = 1_500;
const BATTERY_INTERVAL_MS: u64 = 60_000;
const BATTERY_MAX_AGE_SECS: u64 = 24 * 60 * 60;
const MAX_TIMEOUTS: u8 = 3;
const NO_ADAPTER_RETRY_MS: u64 = 10_000;
const COMMAND_TIMEOUT: Duration = Duration::from_secs(15);
/// Reopening right after a close failed with br-connection-create-socket
/// while the earbuds were still tearing down the old channel.
const RECONNECT_COOLDOWN_MS: u64 = 1_000;

static VERBOSE: AtomicBool = AtomicBool::new(false);

macro_rules! info {
    ($($arg:tt)*) => { eprintln!($($arg)*) };
}
macro_rules! debug {
    ($($arg:tt)*) => { if VERBOSE.load(Ordering::Relaxed) { eprintln!($($arg)*) } };
}

pub struct Options {
    pub device: Option<Address>,
    pub auto_connect: bool,
    pub poll: Duration,
    pub verbose: bool,
}

type Done = oneshot::Sender<Result<(), String>>;

enum Cmd {
    Set(Mode, Done),
    Cycle(Done),
    Refresh(Done),
    Reconnect(Done),
    Disconnect(Done),
}

enum Event {
    AdapterChanged,
    DeviceConnected(Address, bool),
    Packet(u64, Packet),
    LinkClosed(u64),
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum OpKind {
    Get,
    Battery,
    AppVersion,
    Set(Mode),
    /// Resolved to a SET when it reaches the front; `read` once a GET was queued for it.
    Cycle {
        read: bool,
    },
}

struct Op {
    kind: OpKind,
    done: Option<Done>,
}

impl Op {
    fn new(kind: OpKind) -> Self {
        Op { kind, done: None }
    }

    fn finish(self, result: Result<(), String>) {
        if let Some(done) = self.done {
            let _ = done.send(result);
        }
    }

    fn is_set(&self) -> bool {
        matches!(self.kind, OpKind::Set(_) | OpKind::Cycle { .. })
    }
}

struct InFlight {
    op: Op,
    command: u16,
    deadline: u64,
}

struct Link {
    id: u64,
    write: bluer::rfcomm::stream::OwnedWriteHalf,
    reader: JoinHandle<()>,
    last_write: u64,
}

pub async fn run(opts: Options) -> Result<()> {
    VERBOSE.store(opts.verbose, Ordering::Relaxed);
    let path = ipc::socket_path();
    if UnixStream::connect(&path).await.is_ok() {
        bail!("another daemon is already listening on {}", path.display());
    }
    let _ = std::fs::remove_file(&path);
    let listener =
        UnixListener::bind(&path).with_context(|| format!("binding {}", path.display()))?;
    std::fs::set_permissions(&path, std::fs::Permissions::from_mode(0o600))?;

    let (status_tx, status_rx) = watch::channel(Status::default());
    let (cmd_tx, cmd_rx) = mpsc::channel(32);
    tokio::spawn(serve(listener, status_rx, cmd_tx));

    let mut worker = Worker::new(opts, status_tx, cmd_rx).await?;
    info!("listening on {}", path.display());
    let mut term = tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())?;
    tokio::select! {
        _ = worker.run() => {}
        _ = tokio::signal::ctrl_c() => {}
        _ = term.recv() => {}
    }
    info!("shutting down");
    worker.drop_link(None).await;
    let _ = std::fs::remove_file(&path);
    Ok(())
}

struct Worker {
    opts: Options,
    session: Session,
    profile: ProfileHandle,
    adapter: Option<Adapter>,
    adapter_events: Option<JoinHandle<()>>,
    device: Option<Device>,
    device_events: Option<JoinHandle<()>>,
    audio_connected: bool,
    link: Option<Link>,
    link_seq: u64,
    link_closed_at: Option<u64>,
    queue: VecDeque<Op>,
    in_flight: Option<InFlight>,
    tracker: ModeTracker,
    next_get: u64,
    next_battery: u64,
    timeouts: u8,
    connect_at: Option<u64>,
    resolve_at: Option<u64>,
    status: Status,
    status_tx: watch::Sender<Status>,
    cmd_rx: mpsc::Receiver<Cmd>,
    ev_tx: mpsc::UnboundedSender<Event>,
    ev_rx: mpsc::UnboundedReceiver<Event>,
    started: Instant,
}

impl Worker {
    async fn new(
        opts: Options,
        status_tx: watch::Sender<Status>,
        cmd_rx: mpsc::Receiver<Cmd>,
    ) -> Result<Self> {
        let session = Session::new().await.context("connecting to BlueZ")?;
        let profile = session
            .register_profile(Profile {
                uuid: SPP_UUID,
                name: Some("MoonMode".into()),
                role: Some(Role::Client),
                require_authentication: Some(false),
                require_authorization: Some(false),
                auto_connect: Some(false),
                ..Default::default()
            })
            .await
            .context("registering the serial-port profile with BlueZ")?;
        let (ev_tx, ev_rx) = mpsc::unbounded_channel();
        Ok(Worker {
            opts,
            session,
            profile,
            adapter: None,
            adapter_events: None,
            device: None,
            device_events: None,
            audio_connected: false,
            link: None,
            link_seq: 0,
            link_closed_at: None,
            queue: VecDeque::new(),
            in_flight: None,
            tracker: ModeTracker::default(),
            next_get: 0,
            next_battery: 0,
            timeouts: 0,
            connect_at: None,
            resolve_at: None,
            status: Status::default(),
            status_tx,
            cmd_rx,
            ev_tx,
            ev_rx,
            started: Instant::now(),
        })
    }

    fn now(&self) -> u64 {
        self.started.elapsed().as_millis() as u64
    }

    async fn run(&mut self) {
        self.resolve().await;
        if self.audio_connected && self.opts.auto_connect {
            self.connect_at = Some(0);
        }
        loop {
            self.pump().await;
            self.publish();
            let delay = self
                .next_wake()
                .map(|at| Duration::from_millis(at.saturating_sub(self.now())));
            let sleep = async move {
                match delay {
                    Some(d) => tokio::time::sleep(d).await,
                    None => futures::future::pending().await,
                }
            };
            tokio::select! {
                cmd = self.cmd_rx.recv() => match cmd {
                    Some(cmd) => self.on_cmd(cmd).await,
                    None => return,
                },
                Some(ev) = self.ev_rx.recv() => self.on_event(ev).await,
                _ = sleep => {}
            }
        }
    }

    fn publish(&mut self) {
        self.status.state = match (&self.adapter, &self.device, &self.link) {
            (None, _, _) => State::NoAdapter,
            (_, None, _) => State::NoDevice,
            (_, _, Some(_)) => State::Connected,
            _ if self.status.state == State::Connecting => State::Connecting,
            _ if !self.audio_connected => State::Offline,
            _ if self.status.state == State::Unavailable => State::Unavailable,
            _ => State::Idle,
        };
        if self.link.is_none() {
            self.status.mode = None;
        }
        let now = unix_now();
        if self
            .status
            .battery
            .is_some_and(|b| now.saturating_sub(b.measured_at) > BATTERY_MAX_AGE_SECS)
        {
            self.status.battery = None;
        }
        self.status_tx.send_if_modified(|s| {
            let changed = serde_json::to_value(&*s).ok() != serde_json::to_value(&self.status).ok();
            if changed {
                *s = self.status.clone();
            }
            changed
        });
    }

    fn next_wake(&self) -> Option<u64> {
        let mut wake: Vec<u64> = Vec::new();
        wake.extend(self.connect_at);
        wake.extend(self.resolve_at);
        if let Some(link) = &self.link {
            match &self.in_flight {
                Some(f) => wake.push(f.deadline),
                None if !self.queue.is_empty() => wake.push(link.last_write + WRITE_GAP_MS),
                None => {
                    wake.push(self.next_get.max(self.tracker.poll_after()));
                    wake.push(self.next_battery);
                }
            }
        }
        wake.into_iter().min()
    }

    // ---- Bluetooth discovery ------------------------------------------------

    async fn resolve(&mut self) {
        self.resolve_at = None;
        let adapter = match self.session.default_adapter().await {
            Ok(a) if a.is_powered().await.unwrap_or(false) => Some(a),
            Ok(a) => {
                // Keep listening on an unpowered adapter so power-on is noticed.
                self.watch_adapter(&a).await;
                None
            }
            Err(_) => None,
        };
        let Some(adapter) = adapter else {
            if self.adapter.take().is_some() || self.device.is_some() {
                info!("Bluetooth adapter unavailable");
            }
            self.set_device(None).await;
            if self.adapter_events.is_none() {
                self.resolve_at = Some(self.now() + NO_ADAPTER_RETRY_MS);
            }
            return;
        };
        if self.adapter.as_ref().map(|a| a.name()) != Some(adapter.name()) {
            self.watch_adapter(&adapter).await;
        }
        self.adapter = Some(adapter.clone());
        let device = find_device(&adapter, self.opts.device).await;
        self.set_device(device).await;
    }

    async fn watch_adapter(&mut self, adapter: &Adapter) {
        if let Some(task) = self.adapter_events.take() {
            task.abort();
        }
        let Ok(events) = adapter.events().await else {
            return;
        };
        let tx = self.ev_tx.clone();
        self.adapter_events = Some(tokio::spawn(async move {
            futures::pin_mut!(events);
            while let Some(ev) = events.next().await {
                let relevant = matches!(
                    ev,
                    AdapterEvent::DeviceAdded(_)
                        | AdapterEvent::DeviceRemoved(_)
                        | AdapterEvent::PropertyChanged(AdapterProperty::Powered(_))
                );
                if relevant && tx.send(Event::AdapterChanged).is_err() {
                    return;
                }
            }
        }));
    }

    async fn set_device(&mut self, device: Option<Device>) {
        let same =
            self.device.as_ref().map(Device::address) == device.as_ref().map(Device::address);
        if !same {
            self.drop_link(None).await;
            if let Some(task) = self.device_events.take() {
                task.abort();
            }
            self.status.message = None;
            if let Some(d) = &device {
                info!(
                    "using {} ({})",
                    d.name().await.ok().flatten().unwrap_or_default(),
                    d.address()
                );
                self.device_events = Some(tokio::spawn(forward_connection(
                    d.clone(),
                    self.ev_tx.clone(),
                )));
            }
            self.audio_connected = false;
        }
        let connected = match &device {
            // A failed read keeps what is known; device events correct it.
            Some(d) => d
                .is_connected()
                .await
                .unwrap_or(same && self.audio_connected),
            None => false,
        };
        self.status.device = match &device {
            Some(d) => Some(DeviceInfo {
                address: d.address().to_string(),
                name: d.alias().await.unwrap_or_else(|_| DEVICE_NAME.into()),
                firmware: self
                    .status
                    .device
                    .as_ref()
                    .filter(|_| same)
                    .and_then(|i| i.firmware.clone()),
            }),
            None => None,
        };
        if !same {
            self.status.battery = None;
        }
        self.device = device;
        self.on_audio(connected).await;
    }

    /// The earbuds connected or disconnected for audio. Several sources report
    /// the same change, so repeats are ignored.
    async fn on_audio(&mut self, connected: bool) {
        if connected == self.audio_connected {
            return;
        }
        info!(
            "earbuds {}",
            if connected {
                "connected"
            } else {
                "disconnected"
            }
        );
        self.audio_connected = connected;
        self.status.message = None;
        if connected {
            if self.status.state == State::Unavailable {
                self.status.state = State::Idle;
            }
            if self.opts.auto_connect && self.link.is_none() {
                self.connect_at = Some(self.now() + AUTO_CONNECT_DELAY_MS);
            }
        } else {
            self.connect_at = None;
            self.drop_link(None).await;
        }
    }

    // ---- Events and commands ----------------------------------------------

    async fn on_event(&mut self, ev: Event) {
        match ev {
            Event::AdapterChanged => self.resolve().await,
            Event::DeviceConnected(addr, connected) => {
                if self.device.as_ref().map(Device::address) == Some(addr) {
                    self.on_audio(connected).await;
                }
            }
            Event::Packet(id, packet) if self.link.as_ref().is_some_and(|l| l.id == id) => {
                self.on_packet(packet)
            }
            Event::LinkClosed(id) if self.link.as_ref().is_some_and(|l| l.id == id) => {
                info!("control channel closed by the earbuds");
                self.drop_link(Some(
                    "Connection lost. Another app or device may have taken the control channel."
                        .into(),
                ))
                .await;
            }
            Event::Packet(..) | Event::LinkClosed(_) => {}
        }
    }

    async fn on_cmd(&mut self, cmd: Cmd) {
        match cmd {
            Cmd::Set(mode, done) => {
                self.submit(Op {
                    kind: OpKind::Set(mode),
                    done: Some(done),
                })
                .await
            }
            Cmd::Cycle(done) => {
                self.submit(Op {
                    kind: OpKind::Cycle { read: false },
                    done: Some(done),
                })
                .await
            }
            Cmd::Refresh(done) => {
                if self.link.is_none() {
                    let _ = done.send(Err(self.not_connected_reason()));
                    return;
                }
                self.next_get = 0;
                self.next_battery = 0;
                let _ = done.send(Ok(()));
            }
            Cmd::Reconnect(done) => {
                self.drop_link(None).await;
                self.status.state = State::Idle;
                self.resolve().await;
                let result = if self.can_connect() {
                    self.connect().await
                } else {
                    Err(self.not_connected_reason())
                };
                let _ = done.send(result);
            }
            Cmd::Disconnect(done) => {
                self.connect_at = None;
                self.drop_link(None).await;
                self.status.state = State::Idle;
                self.status.message = None;
                let _ = done.send(Ok(()));
            }
        }
    }

    /// Queues a mode command ahead of reads, keeping only the latest pending one.
    async fn submit(&mut self, op: Op) {
        if self.link.is_none() {
            if !self.can_connect() {
                op.finish(Err(self.not_connected_reason()));
                return;
            }
            if let Err(e) = self.connect().await {
                op.finish(Err(e));
                return;
            }
        }
        if let Some(pos) = self.queue.iter().position(Op::is_set) {
            let old = self.queue.remove(pos).unwrap();
            old.finish(Err("replaced by a newer command".into()));
        }
        let pos = self
            .queue
            .iter()
            .position(|o| !o.is_set())
            .unwrap_or(self.queue.len());
        self.queue.insert(pos, op);
    }

    fn can_connect(&self) -> bool {
        self.device.is_some() && self.audio_connected
    }

    fn not_connected_reason(&self) -> String {
        match (&self.adapter, &self.device) {
            (None, _) => "Bluetooth is off".into(),
            (_, None) => format!("no paired {DEVICE_NAME} found"),
            _ if !self.audio_connected => "the earbuds are not connected to this computer".into(),
            _ => self
                .status
                .message
                .clone()
                .unwrap_or_else(|| "the control channel is not open".into()),
        }
    }

    // ---- Link -----------------------------------------------------------------

    async fn connect(&mut self) -> Result<(), String> {
        self.connect_at = None;
        let Some(device) = self.device.clone() else {
            return Err(self.not_connected_reason());
        };
        self.status.state = State::Connecting;
        self.status.message = None;
        self.publish();
        if let Some(closed) = self.link_closed_at {
            let wait = (closed + RECONNECT_COOLDOWN_MS).saturating_sub(self.now());
            tokio::time::sleep(Duration::from_millis(wait)).await;
        }
        let started = Instant::now();
        let result = open_rfcomm(&device, &mut self.profile).await;
        let stream = match result {
            Ok(s) => s,
            Err(e) => {
                info!(
                    "control channel failed after {} ms: {e:#}",
                    started.elapsed().as_millis()
                );
                let message =
                    "Couldn't open the control channel. Another app or device may be using it.";
                self.status.state = State::Unavailable;
                self.status.message = Some(message.into());
                for op in self.queue.drain(..) {
                    op.finish(Err(message.into()));
                }
                let _ = tokio::time::timeout(
                    Duration::from_secs(2),
                    device.disconnect_profile(&SPP_UUID),
                )
                .await;
                return Err(message.into());
            }
        };
        info!(
            "control channel open in {} ms",
            started.elapsed().as_millis()
        );
        self.link_seq += 1;
        let id = self.link_seq;
        let (mut read, write) = stream.into_split();
        let tx = self.ev_tx.clone();
        let reader = tokio::spawn(async move {
            let mut frames = protocol::Reader::default();
            let mut buf = [0u8; 1024];
            loop {
                match read.read(&mut buf).await {
                    Ok(0) | Err(_) => break,
                    Ok(n) => {
                        debug!("rx {}", hex(&buf[..n]));
                        for p in frames.feed(&buf[..n]) {
                            if tx.send(Event::Packet(id, p)).is_err() {
                                return;
                            }
                        }
                    }
                }
            }
            let _ = tx.send(Event::LinkClosed(id));
        });
        self.link = Some(Link {
            id,
            write,
            reader,
            last_write: 0,
        });
        self.status.state = State::Connected;
        self.tracker.reset();
        self.timeouts = 0;
        self.queue.push_back(Op::new(OpKind::Get));
        self.queue.push_back(Op::new(OpKind::Battery));
        self.queue.push_back(Op::new(OpKind::AppVersion));
        let now = self.now();
        self.next_get = now + self.opts.poll.as_millis() as u64;
        self.next_battery = now + BATTERY_INTERVAL_MS;
        Ok(())
    }

    /// Closes the link and fails pending commands. A SET whose write had
    /// started is never repeated: its bytes may already have arrived.
    async fn drop_link(&mut self, message: Option<String>) {
        let had_link = self.link.is_some();
        if let Some(link) = self.link.take() {
            link.reader.abort();
            drop(link.write);
        }
        let reason = message.clone().unwrap_or_else(|| "disconnected".into());
        if let Some(f) = self.in_flight.take() {
            f.op.finish(Err(reason.clone()));
        }
        for op in self.queue.drain(..) {
            op.finish(Err(reason.clone()));
        }
        self.tracker.reset();
        self.status.mode = None;
        if message.is_some() {
            self.status.message = message;
        }
        if had_link {
            if let Some(d) = &self.device {
                let _ =
                    tokio::time::timeout(Duration::from_secs(2), d.disconnect_profile(&SPP_UUID))
                        .await;
            }
            self.link_closed_at = Some(self.now());
        }
    }

    async fn pump(&mut self) {
        let now = self.now();
        if self.resolve_at.is_some_and(|t| now >= t) {
            self.resolve().await;
        }
        if self.link.is_none() {
            if self.connect_at.is_some_and(|t| now >= t) {
                if self.can_connect() {
                    let _ = self.connect().await;
                } else {
                    self.connect_at = None;
                }
            }
            return;
        }
        if let Some(f) = &self.in_flight {
            if now < f.deadline {
                return;
            }
            let f = self.in_flight.take().unwrap();
            debug!("timeout waiting for {:04X}", f.command);
            f.op.finish(Err("the earbuds did not answer".into()));
            self.timeouts += 1;
            if self.timeouts >= MAX_TIMEOUTS {
                info!("{MAX_TIMEOUTS} requests unanswered; closing the control channel");
                self.drop_link(Some("The earbuds stopped answering.".into()))
                    .await;
                return;
            }
        }
        let last_write = self.link.as_ref().map_or(0, |l| l.last_write);
        if now < last_write + WRITE_GAP_MS {
            return;
        }
        if self.queue.is_empty() {
            if now >= self.next_get && self.tracker.may_poll(now) {
                self.queue.push_back(Op::new(OpKind::Get));
                self.next_get = now + self.opts.poll.as_millis() as u64;
            } else if now >= self.next_battery {
                self.queue.push_back(Op::new(OpKind::Battery));
                self.next_battery = now + BATTERY_INTERVAL_MS;
            }
        }
        let Some(mut op) = self.queue.pop_front() else {
            return;
        };
        if let OpKind::Cycle { read } = op.kind {
            match self.status.mode {
                Some(m) => op.kind = OpKind::Set(m.next()),
                None if !read => {
                    op.kind = OpKind::Cycle { read: true };
                    self.queue.push_front(op);
                    self.queue.push_front(Op::new(OpKind::Get));
                    return Box::pin(self.pump()).await;
                }
                None => {
                    op.finish(Err("the current mode is unknown".into()));
                    return;
                }
            }
        }
        let packet = match op.kind {
            OpKind::Get => protocol::get_mode(),
            OpKind::Battery => protocol::get_battery(),
            OpKind::AppVersion => Packet::new(protocol::GET_APP_VERSION, &[]),
            OpKind::Set(mode) => protocol::set_mode(mode),
            OpKind::Cycle { .. } => unreachable!(),
        };
        let bytes = packet.to_rfcomm();
        debug!("tx {}", hex(&bytes));
        let link = self.link.as_mut().unwrap();
        let written = tokio::time::timeout(WRITE_TIMEOUT, link.write.write_all(&bytes)).await;
        link.last_write = self.started.elapsed().as_millis() as u64;
        if !matches!(written, Ok(Ok(()))) {
            info!("write failed; closing the control channel");
            op.finish(Err("write failed".into()));
            self.drop_link(Some("Connection lost.".into())).await;
            return;
        }
        match op.kind {
            // SET has no reply: a completed write is the success signal.
            OpKind::Set(mode) => {
                info!("mode set to {}", mode.label());
                self.status.mode = Some(mode);
                self.tracker.on_set(mode, self.now());
                op.finish(Ok(()));
            }
            _ => {
                self.in_flight = Some(InFlight {
                    op,
                    command: packet.command,
                    deadline: self.now() + REPLY_TIMEOUT_MS,
                })
            }
        }
    }

    fn on_packet(&mut self, packet: Packet) {
        let answered = self
            .in_flight
            .as_ref()
            .is_some_and(|f| packet.answers(f.command));
        if !answered {
            debug!(
                "unsolicited {:04X} {}",
                packet.command,
                hex(&packet.payload)
            );
            // The earbuds have not been seen to push events, but take one if they do.
            if let Some(mode) = protocol::decode_mode(&packet)
                && self.tracker.accept(mode, self.now())
            {
                self.status.mode = Some(mode);
            }
            return;
        }
        let f = self.in_flight.take().unwrap();
        self.timeouts = 0;
        if packet.is_error() {
            debug!(
                "error reply {:04X} {}",
                packet.command,
                hex(&packet.payload)
            );
            f.op.finish(Err("the earbuds rejected the request".into()));
            return;
        }
        match f.op.kind {
            OpKind::Get => {
                if let Some(mode) = protocol::decode_mode(&packet)
                    && self.tracker.accept(mode, self.now())
                {
                    if self.status.mode != Some(mode) {
                        info!("mode is {}", mode.label());
                    }
                    self.status.mode = Some(mode);
                }
            }
            OpKind::Battery => {
                if let Some(b) = protocol::decode_battery(&packet) {
                    self.status.battery = Some(BatteryInfo {
                        left: b.left,
                        right: b.right,
                        measured_at: unix_now(),
                    });
                }
            }
            OpKind::AppVersion => {
                if let (Some(v), Some(d)) =
                    (protocol::decode_ascii(&packet), self.status.device.as_mut())
                {
                    d.firmware = Some(v);
                }
            }
            OpKind::Set(_) | OpKind::Cycle { .. } => {}
        }
        f.op.finish(Ok(()));
    }
}

/// Forwards the device's Connected property to the worker.
///
/// bluer ends a device's event stream when BlueZ removes *any* interface from
/// the device object, and BlueZ removes Battery1 and MediaControl1 when the
/// earbuds disconnect. So the stream is reopened whenever it ends, and the
/// current value is reported after each (re)subscription in case a change
/// happened in between.
async fn forward_connection(device: Device, tx: mpsc::UnboundedSender<Event>) {
    let addr = device.address();
    loop {
        match device.events().await {
            Ok(events) => {
                if let Ok(c) = device.is_connected().await
                    && tx.send(Event::DeviceConnected(addr, c)).is_err()
                {
                    return;
                }
                futures::pin_mut!(events);
                while let Some(DeviceEvent::PropertyChanged(p)) = events.next().await {
                    if let DeviceProperty::Connected(c) = p
                        && tx.send(Event::DeviceConnected(addr, c)).is_err()
                    {
                        return;
                    }
                }
                debug!("device event stream ended; resubscribing");
            }
            Err(e) => debug!("device events unavailable: {e}"),
        }
        if tx.is_closed() {
            return;
        }
        tokio::time::sleep(Duration::from_millis(500)).await;
    }
}

/// Picks the configured address, or the paired Space Travel 2, preferring one
/// that is connected.
async fn find_device(adapter: &Adapter, wanted: Option<Address>) -> Option<Device> {
    let addresses = adapter.device_addresses().await.ok()?;
    let mut fallback = None;
    for addr in addresses {
        if wanted.is_some_and(|w| w != addr) {
            continue;
        }
        let Ok(device) = adapter.device(addr) else {
            continue;
        };
        if !device.is_paired().await.unwrap_or(false) {
            continue;
        }
        if wanted.is_none() && device.name().await.ok().flatten().as_deref() != Some(DEVICE_NAME) {
            continue;
        }
        if device.is_connected().await.unwrap_or(false) {
            return Some(device);
        }
        fallback.get_or_insert(device);
    }
    fallback
}

/// Asks BlueZ to connect the serial-port profile; BlueZ finds the RFCOMM
/// channel through SDP and hands the connected socket to our profile.
async fn open_rfcomm(device: &Device, profile: &mut ProfileHandle) -> Result<Stream> {
    match open_rfcomm_once(device, profile).await {
        Err(e)
            if e.downcast_ref::<bluer::Error>()
                .is_some_and(|e| e.kind == bluer::ErrorKind::AlreadyConnected) =>
        {
            // BlueZ still thinks an earlier connection is open.
            let _ = device.disconnect_profile(&SPP_UUID).await;
            open_rfcomm_once(device, profile).await
        }
        other => other,
    }
}

async fn open_rfcomm_once(device: &Device, profile: &mut ProfileHandle) -> Result<Stream> {
    let addr = device.address();
    let connect = device.connect_profile(&SPP_UUID);
    tokio::pin!(connect);
    let deadline = tokio::time::sleep(CONNECT_TIMEOUT);
    tokio::pin!(deadline);
    loop {
        tokio::select! {
            result = &mut connect => {
                result?;
                // BlueZ answers ConnectProfile only after NewConnection, so the
                // request should already be waiting.
                let req = tokio::time::timeout(Duration::from_secs(1), profile.next())
                    .await
                    .ok()
                    .flatten()
                    .context("BlueZ connected the profile but handed over no socket")?;
                return Ok(req.accept()?);
            }
            req = profile.next() => {
                let req = req.context("BlueZ profile registration ended")?;
                if req.device() != addr {
                    req.reject(ReqError::Rejected);
                    continue;
                }
                let stream = req.accept()?;
                let _ = tokio::time::timeout(Duration::from_secs(2), &mut connect).await;
                return Ok(stream);
            }
            _ = &mut deadline => bail!("timed out after {} s", CONNECT_TIMEOUT.as_secs()),
        }
    }
}

// ---- Socket server -----------------------------------------------------------

async fn serve(listener: UnixListener, status: watch::Receiver<Status>, cmds: mpsc::Sender<Cmd>) {
    loop {
        let Ok((stream, _)) = listener.accept().await else {
            continue;
        };
        let (status, cmds) = (status.clone(), cmds.clone());
        tokio::spawn(async move {
            if let Err(e) = handle_client(stream, status, cmds).await {
                debug!("client error: {e:#}");
            }
        });
    }
}

async fn handle_client(
    stream: UnixStream,
    status: watch::Receiver<Status>,
    cmds: mpsc::Sender<Cmd>,
) -> Result<()> {
    let (read, mut write) = stream.into_split();
    let mut line = String::new();
    tokio::time::timeout(
        Duration::from_secs(5),
        BufReader::new(read.take(4096)).read_line(&mut line),
    )
    .await??;
    if let Ok(Request::Watch) = serde_json::from_str::<Request>(&line) {
        return stream_status(write, status).await;
    }
    let reply = match serde_json::from_str::<Request>(&line) {
        Err(e) => Reply {
            ok: false,
            error: Some(format!("bad request: {e}")),
            status: status.borrow().clone(),
        },
        Ok(Request::Status) => Reply {
            ok: true,
            error: None,
            status: status.borrow().clone(),
        },
        Ok(request) => {
            let (tx, rx) = oneshot::channel();
            let cmd = match request {
                Request::Set { mode } => Cmd::Set(mode, tx),
                Request::Cycle => Cmd::Cycle(tx),
                Request::Refresh => Cmd::Refresh(tx),
                Request::Reconnect => Cmd::Reconnect(tx),
                Request::Disconnect => Cmd::Disconnect(tx),
                Request::Status | Request::Watch => unreachable!(),
            };
            cmds.send(cmd)
                .await
                .ok()
                .context("daemon is shutting down")?;
            let result = match tokio::time::timeout(COMMAND_TIMEOUT, rx).await {
                Ok(Ok(r)) => r,
                Ok(Err(_)) => Err("command dropped".into()),
                Err(_) => Err("timed out".into()),
            };
            // The worker answers before it publishes the state the command
            // produced, so wait for the next publish rather than any unseen one.
            let mut status = status.clone();
            status.borrow_and_update();
            let _ = tokio::time::timeout(Duration::from_millis(50), status.changed()).await;
            let snapshot = status.borrow().clone();
            match result {
                Ok(()) => Reply {
                    ok: true,
                    error: None,
                    status: snapshot,
                },
                Err(e) => Reply {
                    ok: false,
                    error: Some(e),
                    status: snapshot,
                },
            }
        }
    };
    let mut out = serde_json::to_string(&reply)?;
    out.push('\n');
    write.write_all(out.as_bytes()).await?;
    Ok(())
}

/// Writes the status now, on every change, and every 30 seconds, until the
/// client goes away.
async fn stream_status(
    mut write: tokio::net::unix::OwnedWriteHalf,
    mut status: watch::Receiver<Status>,
) -> Result<()> {
    loop {
        let mut line = serde_json::to_string(&*status.borrow_and_update())?;
        line.push('\n');
        write.write_all(line.as_bytes()).await?;
        if let Ok(Err(_)) = tokio::time::timeout(Duration::from_secs(30), status.changed()).await {
            return Ok(());
        }
    }
}

fn unix_now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

fn hex(bytes: &[u8]) -> String {
    bytes
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(" ")
}
