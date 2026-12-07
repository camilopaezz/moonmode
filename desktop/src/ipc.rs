//! The daemon's local socket: one JSON request line, one JSON reply line.
//!
//! ```text
//! → {"cmd":"set","mode":"anc"}
//! ← {"ok":true,"status":{...}}
//! ```

use std::path::PathBuf;
use std::time::Duration;

use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::UnixStream;

use crate::protocol::Mode;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "cmd", rename_all = "snake_case")]
pub enum Request {
    Status,
    /// Keeps the connection open and writes one [`Status`] line per change,
    /// and again every 30 seconds so a reader can tell the stream is alive.
    Watch,
    Set {
        mode: Mode,
    },
    Cycle,
    Refresh,
    Reconnect,
    Disconnect,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum State {
    /// Bluetooth is off or there is no adapter.
    NoAdapter,
    /// No paired Space Travel 2 (or the configured address) was found.
    NoDevice,
    /// The earbuds are paired but not connected to this computer.
    Offline,
    /// Connected for audio; the control channel is closed.
    Idle,
    Connecting,
    Connected,
    /// The control channel could not be opened, typically because another app
    /// or device holds it. Not retried automatically.
    Unavailable,
    /// The daemon is not running. Only reported by the CLI.
    NoDaemon,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
pub struct DeviceInfo {
    pub address: String,
    pub name: String,
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub firmware: Option<String>,
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize)]
pub struct BatteryInfo {
    pub left: Option<u8>,
    pub right: Option<u8>,
    /// Unix seconds of the reading.
    pub measured_at: u64,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Status {
    pub state: State,
    pub device: Option<DeviceInfo>,
    /// The mode last reported or set while connected; `null` when not connected.
    pub mode: Option<Mode>,
    /// The last battery reading, kept after disconnecting. Readings older than
    /// 24 hours are dropped.
    pub battery: Option<BatteryInfo>,
    /// A short explanation for the current state, such as why a connect failed.
    pub message: Option<String>,
}

impl Default for Status {
    fn default() -> Self {
        Status {
            state: State::NoAdapter,
            device: None,
            mode: None,
            battery: None,
            message: None,
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct Reply {
    pub ok: bool,
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub error: Option<String>,
    pub status: Status,
}

impl Status {
    pub fn no_daemon(message: String) -> Self {
        Status {
            state: State::NoDaemon,
            message: Some(message),
            ..Status::default()
        }
    }
}

pub fn socket_path() -> PathBuf {
    let base = std::env::var_os("XDG_RUNTIME_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(std::env::temp_dir);
    base.join("moonmode.sock")
}

/// Prints the daemon's status as JSON lines until stdout closes. While the
/// daemon is not running it prints a `no_daemon` status and retries, so a
/// long-lived reader such as the Noctalia plugin survives daemon restarts.
pub async fn watch() -> Result<()> {
    use std::io::Write;
    let mut stdout = std::io::stdout();
    let mut last_down: Option<String> = None;
    let mut down_since_print = Duration::ZERO;
    loop {
        if let Ok(stream) = UnixStream::connect(socket_path()).await {
            last_down = None;
            let (read, mut write) = stream.into_split();
            write.write_all(b"{\"cmd\":\"watch\"}\n").await?;
            let mut lines = BufReader::new(read).lines();
            while let Ok(Some(line)) = lines.next_line().await {
                writeln!(stdout, "{line}")?;
                stdout.flush()?;
            }
        }
        let message = format!(
            "daemon not running (no socket at {})",
            socket_path().display()
        );
        if last_down.as_ref() != Some(&message) || down_since_print >= Duration::from_secs(30) {
            writeln!(
                stdout,
                "{}",
                serde_json::to_string(&Status::no_daemon(message.clone()))?
            )?;
            stdout.flush()?;
            last_down = Some(message);
            down_since_print = Duration::ZERO;
        }
        tokio::time::sleep(Duration::from_secs(2)).await;
        down_since_print += Duration::from_secs(2);
    }
}

/// Sends one request to the running daemon.
pub async fn call(request: &Request, timeout: Duration) -> Result<Reply> {
    let path = socket_path();
    let stream = UnixStream::connect(&path)
        .await
        .with_context(|| format!("daemon not running (no socket at {})", path.display()))?;
    let (read, mut write) = stream.into_split();
    let mut line = serde_json::to_string(request)?;
    line.push('\n');
    write.write_all(line.as_bytes()).await?;
    let mut reply = String::new();
    tokio::time::timeout(timeout, BufReader::new(read).read_line(&mut reply))
        .await
        .context("daemon did not answer in time")??;
    serde_json::from_str(&reply).context("malformed reply from daemon")
}
