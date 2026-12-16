# Space Travel 2 GAIA feature discovery

## Xiaomi live probe over RFCOMM, 2026-11-30

Xiaomi 21081111RG running Android 17, with Space Travel 2 connected for A2DP.
The installed Moondrop app was `2.27.3c-261120ai` (code `100040`) and was
already stopped. The earbuds reported firmware `1.6.0` on the wire. The
debug-only probe opened one standard SPP socket per run. It allowed two
seconds per reply and recorded every outbound frame and inbound read in the
[raw log](rfcomm-feature-probe-2026-11-30.log).

The tables show exact GAIA bodies. In this capture the wire headers were
`FF 01 00 <payload length>` on TX and `FF 04 00 <payload length>` on RX,
with no checksum. For example, the supported-features request was
`FF 01 00 00 00 1D 00 01`. Command meanings and payload interpretations
use the SDK bundled in the installed Moondrop APK and the live replies.

### BASIC feature and device information

| Read | TX | RX | Interpretation |
|---|---|---|---|
| Supported features | `00 1D 00 01` | `00 1D 01 01 00 05 01 01 01 00 02 08 01 0F 01 10 01 14 01 15 01 0D 01 0E 01` | One complete page with ten feature/version pairs |
| GAIA version | `00 1D 00 00` | `00 1D 01 00 03 01` | The SDK uses the first payload byte for GAIA version `3`. The second byte is retained here as captured. |
| Earbud application version | `00 1D 00 05` | `00 1D 01 05 31 2E 36 2E 30` | ASCII `1.6.0` |
| Variant name | `00 1D 00 04` | `00 1D 01 04 53 70 61 63 65 20 54 72 61 76 65 6C 20 32` | ASCII `Space Travel 2` |
| Serial number | `00 1D 00 03` | `00 1D 01 03 41 42 43 44 45 46 30 31 32 33 34 35 36 37 38 39` | ASCII `ABCDEF0123456789`. It looks like a placeholder, and uniqueness is unverified. |
| Left-bud serial | `00 1D 00 14` | Timeout | Individual serial unavailable in this run |
| Right-bud serial | `00 1D 00 15` | Timeout | Individual serial unavailable in this run |
| Protocol info, version selector | `00 1D 00 0C 07` | Timeout | This selector produced no reply |

The earlier BLE probe timed out on the same supported-features query.
Over RFCOMM, the first payload byte was the SDK's continuation flag
(`00`, final page). The bytes that followed were feature ID and version
pairs in this order:

| ID | SDK feature | Version |
|---|---|---:|
| `05` | MUSIC_PROCESSING | 1 |
| `01` | EARBUD | 1 |
| `00` | BASIC | 2 |
| `08` | AUDIO_CURATION | 1 |
| `0F` | DAC_GAIN | 1 |
| `10` | CODEC_TYPE | 1 |
| `14` | ONEBRINGTWO | 1 |
| `15` | BT_ADDRESS | 1 |
| `0D` | BATTERY | 1 |
| `0E` | VOICE | 1 |

The app can use the RFCOMM application-version and variant reads for device
information. Advertising a feature is evidence for its ID and version. The
probe checked commands only for BASIC, AUDIO_CURATION and BATTERY.

### Push mode and battery reports

The known software SET changed ANC to Off. The next GET after the 60-second
touch window showed ANC again, and there was no SET between the two reads.
The right battery reading went from 90% (`5A`) to 80% (`50`) between the
baseline and final GETs. The left reading stayed `00`. The listener saw no
unsolicited frames during the software SET or touch windows, including
`0x1081`, `0x1083`, `0x1084`, `0x1A80`, or `0x1A81`.

| Operation | TX | RX |
|---|---|---|
| Read starting mode | `00 1D 10 03` | `00 1D 11 03 01 01 00 00` |
| Read baseline battery levels | `00 1D 1A 01 01 02` | `00 1D 1B 01 01 00 02 5A` |
| Register audio-curation | `00 1D 00 07 08` | `00 1D 01 07` |
| Register battery | `00 1D 00 07 0D` | `00 1D 01 07` |
| SET Off, then listen for five seconds | `00 1D 10 04 01` | No acknowledgement or event |
| Read after software SET | `00 1D 10 03` | `00 1D 11 03 00 01 00 00` |
| Read after 60-second touch window and settling delay | `00 1D 10 03` | `00 1D 11 03 01 01 00 00` |
| Read final battery levels | `00 1D 1A 01 01 02` | `00 1D 1B 01 01 00 02 50` |
| Cancel audio-curation | `00 1D 00 08 08` | Timeout |
| Cancel battery | `00 1D 00 08 0D` | Timeout |

Both registration requests got an empty GAIA response despite the advertised
BASIC version 2. Cancellation was attempted for both features before closing
the socket. The capture supports keeping the two-second mode polling and
battery reads. It leaves open whether a different initialization sequence
could enable push events. An official-app RFCOMM trace during the same
changes would test that.

### Audio curation and touch configuration

| Read | TX | RX |
|---|---|---|
| Feature state | `00 1D 10 00` | Timeout |
| Mode count | `00 1D 10 02` | `00 1D 11 02 03 36 01 00` |
| Current mode | `00 1D 10 03` | `00 1D 11 03 00 01 00 00` during discovery |
| Toggle count | `00 1D 10 07` | Timeout |
| Toggle configuration | `00 1D 10 08` | Timeout |
| Scenario configuration | `00 1D 10 0A` | Timeout |
| Current ANC switch configuration | `00 1D 10 29` | `00 1D 11 29 01 01 01 01 00` |

The mode-count parser uses the first payload byte, which was `03`. The
remaining three bytes are recorded without interpretation. In the SDK,
`0x1084` is the scenario-configuration **notification**. Its parser
describes audio contexts such as idle, music playback and calls. The
corresponding `0x100A` read timed out.

`0x1029` is the read with evidence for mode cycling. The SDK routes
the AUDIO_CURATION reply to `CURRENT_ANC_SWITCH_CONF`. In the official
app's separate ANC V3 handler, the five-byte switch configuration decodes
as state, ANC on, ANC off, transparency, then order. Applied to this
reply, that suggests the first four flags are enabled and order `00`
means `ON_OFF_TP` (ANC, Off, Transparency). The payload is confirmed
on this firmware, and the field interpretation is inferred from the
sibling handler. One Off-to-ANC change establishes neither the full
physical cycle nor how a configuration change would affect it.

### Wind mode

From ANC, `00 1D 10 04 03` followed by GET `00 1D 10 03` about three
seconds later returned `00 1D 11 03 01 01 00 00`. A confirmed Off
reference used SET `00 1D 10 04 01` and GET returned
`00 1D 11 03 00 01 00 00`. Repeating Wind from Off returned the same
Off frame. There was no SET acknowledgement or distinct Wind GET byte.
These results show no reported mode change from either reference. They
leave open whether anti-wind processing can change independently of the
reported mode.

### Battery IDs

`00 1D 1A 00` returned `00 1D 1B 00 01 02`, advertising the two earbuds.
The follow-up `00 1D 1A 01 01 02` returned
`00 1D 1B 01 01 00 02 5A`. The charging-case ID `03` was absent from the
advertised list in this configuration, so there is no confirmed case battery
for the app to display.

### Restoration

The read-only discovery session first reported Off. The subscription session
started in ANC, with no mode SET sent by the probe between those reads. The
subscription and Wind sessions each restored their own ANC baseline with
`00 1D 10 04 02` and verified `00 1D 11 03 01 01 00 00`. The final
restoration session returned to the first captured mode with `00 1D 10 04 01`,
verified `00 1D 11 03 00 01 00 00`, then closed the socket.

### Reproduction

Build with JDK 17 and `./gradlew :app:assembleDebug -Pmoonmode.debugSuffix=.dev`
and install the debug APK beside the release app. With the official Moondrop
app stopped and the earbuds connected for audio, run one plan at a time:

```sh
adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.RfcommProbeActivity --es plan discover
adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.RfcommProbeActivity --es plan events-touch
adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.RfcommProbeActivity --es plan wind
adb logcat -s st2-discovery:I
```

Wait for `END` before starting another plan. Make one physical ANC gesture
after `TOUCH OBSERVATION BEGIN`. The `events` plan runs the software SET test
alone. Each mutating plan verifies its starting mode on exit. To recover a
previously captured mode separately, run plan `restore` with
`--es mode Off`, `Anc`, or `Transparency` as appropriate.
