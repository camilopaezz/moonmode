//! MoonMode for Linux: ANC control for SPACE TRAVEL 2 over GAIA RFCOMM.
//!
//! `moonmode daemon` holds the earbuds' control channel; the other commands
//! talk to it over `$XDG_RUNTIME_DIR/moonmode.sock`.

mod daemon;
mod ipc;
mod protocol;
mod tracker;

use std::process::ExitCode;
use std::time::Duration;

use clap::{Parser, Subcommand};

use ipc::{Request, State, Status};
use protocol::Mode;

const EXIT_FAILED: u8 = 1;
const EXIT_NO_DAEMON: u8 = 3;

#[derive(Parser)]
#[command(name = "moonmode", version, about = "ANC control for SPACE TRAVEL 2")]
struct Cli {
    #[command(subcommand)]
    command: Command,
}

#[derive(Subcommand)]
enum Command {
    /// Run the daemon that holds the earbuds' control channel.
    Daemon {
        /// Bluetooth address of the earbuds. Defaults to the paired Space Travel 2.
        #[arg(long, env = "MOONMODE_DEVICE")]
        device: Option<bluer::Address>,
        /// Only connect when a command needs it, not when the earbuds connect.
        #[arg(long)]
        no_auto_connect: bool,
        /// Seconds between mode reads while connected.
        #[arg(long, default_value_t = 5, value_parser = clap::value_parser!(u64).range(1..=600))]
        poll_secs: u64,
        /// Log every frame sent and received.
        #[arg(short, long)]
        verbose: bool,
    },
    /// Show the connection, mode and battery.
    Status {
        #[arg(long)]
        json: bool,
    },
    /// Print the status as a JSON line on every change, until interrupted.
    Watch,
    /// Set the mode: off, anc or transparency (tp).
    Set {
        #[arg(value_parser = parse_mode)]
        mode: Mode,
        #[arg(long)]
        json: bool,
    },
    /// Switch to the next mode: Off → ANC → Transparency → Off.
    Cycle {
        #[arg(long)]
        json: bool,
    },
    /// Read the mode and battery now instead of waiting for the next poll.
    Refresh {
        #[arg(long)]
        json: bool,
    },
    /// Close and reopen the control channel.
    Reconnect {
        #[arg(long)]
        json: bool,
    },
    /// Close the control channel until the earbuds reconnect or a command needs it.
    Disconnect {
        #[arg(long)]
        json: bool,
    },
}

fn parse_mode(s: &str) -> Result<Mode, String> {
    Mode::parse(s).ok_or_else(|| format!("unknown mode '{s}' (use off, anc or transparency)"))
}

#[tokio::main(flavor = "current_thread")]
async fn main() -> ExitCode {
    let cli = Cli::parse();
    let (request, json) = match cli.command {
        Command::Daemon {
            device,
            no_auto_connect,
            poll_secs,
            verbose,
        } => {
            let opts = daemon::Options {
                device,
                auto_connect: !no_auto_connect,
                poll: Duration::from_secs(poll_secs),
                verbose,
            };
            return match daemon::run(opts).await {
                Ok(()) => ExitCode::SUCCESS,
                Err(e) => {
                    eprintln!("moonmode: {e:#}");
                    ExitCode::from(EXIT_FAILED)
                }
            };
        }
        Command::Watch => {
            return match ipc::watch().await {
                Ok(()) => ExitCode::SUCCESS,
                // A closed stdout (the reader went away) ends the watch.
                Err(_) => ExitCode::SUCCESS,
            };
        }
        Command::Status { json } => (Request::Status, json),
        Command::Set { mode, json } => (Request::Set { mode }, json),
        Command::Cycle { json } => (Request::Cycle, json),
        Command::Refresh { json } => (Request::Refresh, json),
        Command::Reconnect { json } => (Request::Reconnect, json),
        Command::Disconnect { json } => (Request::Disconnect, json),
    };

    match ipc::call(&request, Duration::from_secs(20)).await {
        Ok(reply) => {
            if json {
                println!("{}", serde_json::to_string(&reply).unwrap());
            } else {
                if let Some(e) = &reply.error {
                    eprintln!("moonmode: {e}");
                }
                println!("{}", describe(&reply.status));
            }
            if reply.ok {
                ExitCode::SUCCESS
            } else {
                ExitCode::from(EXIT_FAILED)
            }
        }
        Err(e) => {
            if json {
                let reply = ipc::Reply {
                    ok: false,
                    error: Some(format!("{e:#}")),
                    status: Status::no_daemon(format!("{e:#}")),
                };
                println!("{}", serde_json::to_string(&reply).unwrap());
            } else {
                eprintln!("moonmode: {e:#}");
            }
            ExitCode::from(EXIT_NO_DAEMON)
        }
    }
}

/// One line, for example `Space Travel 2 · Connected · ANC · L 80% R 70%`.
fn describe(s: &Status) -> String {
    let mut parts = Vec::new();
    parts.push(
        s.device
            .as_ref()
            .map_or_else(|| "Space Travel 2".into(), |d| d.name.clone()),
    );
    parts.push(
        match s.state {
            State::NoAdapter => "Bluetooth off",
            State::NoDevice => "Not paired",
            State::Offline => "Not connected",
            State::Idle => "Control channel closed",
            State::Connecting => "Connecting",
            State::Connected => "Connected",
            State::Unavailable => "Control channel in use",
            State::NoDaemon => "Daemon not running",
        }
        .into(),
    );
    if let Some(mode) = s.mode {
        parts.push(mode.label().into());
    }
    if let Some(b) = s.battery {
        let side = |name: &str, v: Option<u8>| v.map(|v| format!("{name} {v}%"));
        let levels: Vec<_> = [side("L", b.left), side("R", b.right)]
            .into_iter()
            .flatten()
            .collect();
        if !levels.is_empty() {
            let age = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map_or(0, |d| d.as_secs())
                .saturating_sub(b.measured_at);
            let suffix = if age >= 600 {
                format!(" ({} min ago)", age / 60)
            } else {
                String::new()
            };
            parts.push(format!("{}{suffix}", levels.join(" ")));
        }
    }
    let mut line = parts.join(" · ");
    if let Some(m) = &s.message {
        line.push_str(&format!("\n{m}"));
    }
    line
}
