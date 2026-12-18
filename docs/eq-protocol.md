# Space Travel 2 EQ protocol research

Research date: 2026-12-17.

The official Moondrop app selects EQ presets and writes custom (PEQ) curves
through GAIA V3 feature `0x05`, MUSIC_PROCESSING. It uses the same transport,
vendor `001D` and framing as ANC and battery. Preset selection, all reads, and band
writes are verified on the user's earbuds over RFCOMM. Whether a write is
audible at once is not verified by ear.

## Evidence

The official app was downloaded from APKPure and decompiled locally:

- Package: `com.moondroplab.moondrop.moondrop_app`
- Version: `2.28.1c-261211ai`, version code `100042`
- XAPK SHA-256:
  `655ce3b33feacc8c96177807905081c2553ac5bdc46077f0ff0b9f7e12cc7a09`
- JADX version: `1.5.1`

This build is more heavily obfuscated than the `2.26.0c` build in
[battery-protocol.md](battery-protocol.md), so most class names are R8 names.
The app's own log calls still record the original source paths:

| Original source (from log strings) | Role |
|---|---|
| `native/handlers/EqHandler.kt` | Flutter method channel: `setEQ`, `getSyncSelectSet`, `setPEQAwaitable`, `setBluetrumPEQ`, `setEqPostGain` |
| `repository/musicprocessing/MusicProcessingRepositoryImpl.java` | Fetch requests; reads user bands in chunks of 7 |
| `core/gaia/qtil/plugins/v3/V3MusicProcessingPlugin.java` | Builds and parses the GAIA frames below |

`QTILFeature` in this build defines `MUSIC_PROCESSING = 5` and
`EQ_POST_GAIN = 36`.

Device tests used the debug probe (`RfcommProbe.kt`) on a Xiaomi 21081111RG,
earbud firmware 1.6.0, with the Moondrop app force-stopped.

## Commands

Frames are in BLE form, without the RFCOMM `FF` header that `GaiaClassic` adds.
`commandValue = (5 << 9) | (type << 7) | command`, so commands are `0A xx`,
responses `0B xx`, notifications `0A 8x` and errors `0B 8x`.

| Operation | Request | Response data | Verified |
|---|---|---|---|
| EQ state | `00 1D 0A 00` | `01` present, `00` not present | Yes |
| List presets | `00 1D 0A 01` | `[count][id…]` | Yes: `06 00 01 02 03 04 3F` |
| Selected set | `00 1D 0A 02` | `[id]` | Yes |
| Select set | `00 1D 0A 03 <id>` | `01` | Yes |
| User band count | `00 1D 0A 04` | `[n]` | Yes: `05` |
| Read user bands | `00 1D 0A 05 <start> <end>` | band block, below | Yes |
| Write user bands | `00 1D 0A 06 <band block>` | none | Yes, change and restore |

Notifications arrived without a MUSIC_PROCESSING subscription:

| Notification | Frame | Seen |
|---|---|---|
| EQ state | `00 1D 0A 80 <state>` | On every band-count read |
| Selected set changed | `00 1D 0A 81 <id>` | After every select-set command |
| Band change | `00 1D 0A 82 [count][band…]` | Defined in the SDK, not seen |

## Presets

Preset IDs come from the earbuds. Names come from the app; each mapping below
was established by selecting the preset in the Moondrop app and reading the ID it
logged (`onSelectedSetReceived`).

| ID | Moondrop app | Note |
|---|---|---|
| `00` | Reference | The SDK names `0` "OFF"; on this device it is the flat tuning |
| `01` | Bass+ | |
| `02` | Bass− | |
| `03`, `04` | Not shown | Reported by the earbuds; sound not examined |
| `3F` (63) | Custom (Online Interactive DSP) | The user bands below |

The Moondrop app asks for confirmation before applying a preset ("Switching may
cause a brief pop or restart. Lower the volume first."). Switching from `3F` to a
preset and back kept the user bands unchanged.

## User band block

The server tags Space Travel 2 with the app's `/bluetrum` resources, and the
earbuds use the Bluetrum layout: a 4-byte header with pre-gain. All multi-byte
fields are big-endian.

```text
[start][end][preGain: s16] then per band, 7 bytes:
[frequency Hz: u16][Q × 4096: u16][filter type: u8][gain dB × 60: s16]
preGain is dB × 60, signed.
```

The read response repeats `[start][end]` and uses the same block, so a read
response's data is a valid write payload. The app writes at most 7 bands per
command (`setBluetrumSetGains`, chunked) and sends no commit command afterwards.
The app accepts filter types `0..4`. Their meanings are not mapped. The user's
profile stores no type and the earbuds report `0`, which is probably peaking.

The SDK also has the standard Qualcomm layout without pre-gain
(`setUserSetGains`, `[start][end]` then 7-byte bands). Its multi-band encoder
writes overlapping offsets, so the app only uses it for one band at a time. The
Space Travel 2 does not use it.

Example, the user's earbuds with the "ST2 Dusk DSP" community profile:

```text
00 1D 0B 05 00 04 FE C9 | 00 1F 03 33 00 00 B4 | 00 36 04 CC 00 00 5A | 0A 8D 0C CC 00 FE 68 | 1F 23 06 66 00 00 B4 | 2F 3C 0E 66 00 00 B4
            bands 0..4  pre −5.18 dB
                          31 Hz Q 0.2 +3.0 dB   54 Hz Q 0.3 +1.5 dB   2701 Hz Q 0.8 −6.8 dB 7971 Hz Q 0.4 +3.0 dB 12092 Hz Q 0.9 +3.0 dB
```

The profile is not stored with a pre-gain. The app computes it on the phone,
probably in the native `calculatePeqPregain` (`libautoeq-lib.so`), and how it is
derived is not verified.

### Write tests

The earbuds send no response or error to command `06`, so confirm a write by
reading the bands back.

1. `writeback` sent the block it had just read. The second read was
   byte-identical.
2. `bandgain:2:-5.0` changed band 2 (2701 Hz) from −6.8 dB (`FE 68`) to
   −5.0 dB (`FE D4`), leaving every other byte as read. The read-back matched the
   change. After 2 seconds it wrote the original block, and the read-back
   matched the original.

Both tests ran with the custom set (`3F`) selected. The pre-gain stayed as
written, so the earbuds do not recompute it. A tool that changes band gains
must recompute the pre-gain itself to avoid clipping.

## Community profiles

A shared `moondrop://<uuid>` link or QR code names a profile on Moondrop's
server. Both requests are public and need no login:

| Request | Returns |
|---|---|
| `GET https://cdn-service.moondroplab.tech/api/v2/peq-configs/<uuid>` | `data.title`, `data.productUuid`, `data.file` (band file path), `data.independentChannelTuning` |
| `GET https://cdn.moondroplab.tech/<data.file>` | JSON bands: `[{"id","frequency","q","gain","filter"}]`, all strings |

The "ST2 Dusk DSP" profile's bands match the earbuds' read-back exactly, so
the encoding above (Q × 4096, gain × 60) is confirmed.

## Post-gain

`EqHandler` also exposes an EQ post-gain through feature `0x24` (EQ_POST_GAIN):
command `1` get, `2` set (`0..150`, in 0.1 dB), `3` get enabled, `4` set
enabled. The Space Travel 2 does not list `0x24`, so it does not apply. Its
supported-features response (`00 1D 01 01`) is a `00` byte followed by
feature/version pairs: `05` `01` `00` `08` `0F` `10` `14` `15` `0D` `0E`, all version 1
except BASIC (`00`), version 2.

## App integration

The Tuning page, opened from a row on Home, offers the "ST2 Dusk DSP" profile
by 13jaysan, marked as recommended and credited to its author, and the Moondrop app's presets (Reference, Bass+, Bass−). IDs 3 and 4 are
not offered. EQ commands use the shared write queue with their own command kind,
so an EQ failure never ends the session or affects ANC state.

- On connect, the client reads the selected set (`0A 02`).
- Choosing a preset sends `0A 03 <id>`. The earbuds' `0A 81` notification updates
  the selection, so the UI shows the set the earbuds confirmed.
- Dusk DSP selects `3F`, then writes the Dusk block (`DuskDspBands` in
  `EqPreset.kt`), so the custom set holds Dusk even if the Moondrop app changed
  it. Verified on the device: after Bass+ and back to Dusk DSP, the earbuds
  reported set `3F` with the Dusk bands.

## Probe

The debug probe is installed beside a release build with
`./gradlew :app:assembleDebug -Pmoonmode.debugSuffix=.dev`. Close the Moondrop app
first, since it holds the only RFCOMM control connection.

```sh
adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.RfcommProbeActivity \
  --es plan "eq"   # or "preset:1", "preset:63", "subeq", "writeback", "bandgain:2:-5.0"
adb logcat -s st2-probe
```

`eq` logs a decoded line for each MUSIC_PROCESSING response.
