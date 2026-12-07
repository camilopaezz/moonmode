# MoonMode for Linux

ANC control for SPACE TRAVEL 2 from a Linux desktop. `moonmode daemon` holds the
earbuds' GAIA control channel; the other commands talk to it over
`$XDG_RUNTIME_DIR/moonmode.sock`. The [Noctalia plugin](noctalia/moonmode/README.md)
puts it in the bar.

The protocol code is a port of the Android app's (`ble/Gaia.kt`, `GaiaClassic`,
`AncMode.kt`, `BatteryLevels.kt` and the settle rules in `ModePoll`), and its tests
use the captures in [`docs/`](../docs/rfcomm-transport.md).

## Build and install

Requires Rust and BlueZ.

```sh
cargo build --release
install -Dm755 target/release/moonmode ~/.local/bin/moonmode
install -Dm644 moonmode.service ~/.config/systemd/user/moonmode.service
systemctl --user enable --now moonmode
```

## Usage

```console
$ moonmode status
Space Travel 2 · Connected · ANC · L 80% R 70%
$ moonmode set transparency      # off | anc | transparency (tp)
$ moonmode cycle                 # Off → ANC → Transparency → Off
$ moonmode status --json
{"ok":true,"status":{"state":"connected","device":{"address":"…","name":"Space Travel 2","firmware":"1.6.0"},"mode":"anc","battery":{"left":80,"right":70,"measured_at":1796611007},"message":null}}
```

`moonmode watch` prints the status as a JSON line on every change (and every
30 seconds) until stopped, and keeps retrying while the daemon is down.

`refresh` reads mode and battery now, `reconnect` reopens the control channel and
`disconnect` closes it. Every command accepts `--json`. Exit codes: `0` success,
`1` the command failed, `2` bad arguments, `3` the daemon is not running.

`state` is one of `no_adapter`, `no_device`, `offline` (not connected to this
computer), `idle` (connected for audio, control channel closed), `connecting`,
`connected`, `unavailable` (the control channel could not be opened) or, from
the CLI only, `no_daemon`. `mode` is
`null` unless connected. `battery` keeps the last reading for 24 hours; a bud in
the case reports `null`.

Daemon options: `--device <address>` (or `MOONMODE_DEVICE`) when the paired
earbuds are not named "Space Travel 2", `--poll-secs` (default 5),
`--no-auto-connect`, and `--verbose` to log every frame.

## How it connects

The daemon registers a serial-port client profile with BlueZ. When the earbuds
connect for audio it asks BlueZ to connect that profile. BlueZ finds the RFCOMM
channel through SDP and hands over the socket, ready in about 0.4 s. Mode
changes, reads every 5 seconds and a battery read every minute use that one socket.

The earbuds serve one control connection at a time. The daemon connects by itself
only at startup and when the earbuds connect for audio. If the connect fails or
another app or device takes the channel, the daemon does not retry, so it never
fights the official app for it. `set`, `cycle` or `reconnect` try again. Closing
the channel leaves audio connected.

A SET gets no reply, so a completed write counts as success, as on Android. The
daemon reports the requested mode at once, waits 2 seconds before reading again,
and ignores stale reports of the previous mode until two reads agree or
10 seconds pass.
