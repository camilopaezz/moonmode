# MoonMode for Noctalia

A Noctalia bar widget, panel and control-center tile for SPACE TRAVEL 2 earbuds:
switch between Off, ANC and Transparency, and see each bud's battery.

The plugin is a front end for the `moonmode` daemon in [`desktop/`](../../README.md),
which holds the earbuds' Bluetooth control channel. Install and start the daemon
first.

| Field | Value |
| --- | --- |
| ID | `camilopaezz/moonmode` |
| Entries | Service `link`, bar widget `bar`, panel `panel`, shortcut `cycle` |
| Plugin API | 43 |
| Requires | `moonmode` (searched on `PATH`, then `~/.local/bin`, then `~/.cargo/bin`) |

## Install from this checkout

```sh
noctalia msg plugins source add moonmode-dev path /path/to/moonmode/desktop/noctalia
noctalia msg plugins enable camilopaezz/moonmode
```

Then add the **MoonMode** widget from the bar's widget picker, or from the command line:

```sh
noctalia msg config-set widget.moonmode.type '"camilopaezz/moonmode:bar"'
```

and put `"moonmode"` in a bar section such as `bar.default.end`. Script edits
reload on save; manifest edits (`plugin.toml`, such as the panel size) need
`noctalia msg plugins disable` and `enable`.

## Usage

- **Bar widget:** the glyph shows the mode: headphones for Off, a crossed ear for
  ANC, an ear for Transparency, and crossed headphones when the earbuds cannot be
  controlled (red when something needs attention). Next to it is the lower of the
  two battery levels (red at 15% or below), shown while the earbuds are connected.
  Left click cycles Off → ANC → Transparency and right click opens the panel; the
  `left_click` setting swaps them. The tooltip lists the connection, mode and
  battery.
- **Panel:** the three modes as buttons, battery per bud, firmware, and buttons to
  close or reopen the control channel. Opening it reads mode and battery right away.
  When the modes cannot be changed it says why.
- **Control-center tile:** shows the mode, is highlighted while ANC or
  Transparency is on, and cycles the mode on click.
- **On-screen popup:** each mode change shows a popup, including changes made with
  the earbuds' touch controls (picked up by the daemon's 5-second reads).

A mode command opens the control channel when it is closed, so the buttons work
whenever the earbuds are connected to this computer for audio.

## IPC

```sh
noctalia msg plugin camilopaezz/moonmode:link all cycle
noctalia msg plugin camilopaezz/moonmode:link all set anc     # off | anc | transparency
noctalia msg plugin camilopaezz/moonmode:link all refresh
noctalia msg plugin camilopaezz/moonmode:link all reconnect
noctalia msg panel-toggle camilopaezz/moonmode:panel
```

For a Hyprland keybind, `moonmode cycle` works directly too.

## Settings

| Setting | Scope | Default | Description |
| --- | --- | --- | --- |
| `show_osd` | Plugin | `true` | Show a popup when the mode changes |
| `moonmode_bin` | Plugin (advanced) | empty | Path to `moonmode` when it is not found automatically |
| `battery` | Widget | `lowest` | Battery next to the glyph: `lowest` (`80%`), `both` (`L80 R70`) or `off` |
| `left_click` | Widget | `cycle` | `cycle` switches mode on left click and opens the panel on right click; `panel` swaps them |
| `hide_when_disconnected` | Widget | `false` | Hide the widget unless the earbuds are connected |

## How it works

The `link` service runs `moonmode watch`, which prints the daemon's status as a
JSON line on every change and every 30 seconds, and keeps running while the daemon
restarts. The service shares each status with the widget, panel and tile through
`noctalia.state`, and runs their commands as `moonmode <command> --json`. It never
talks to Bluetooth itself.
