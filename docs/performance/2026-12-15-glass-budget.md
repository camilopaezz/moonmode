# Glass blur budget, 2026-12-15

This measurement covers the pass that applied the android-glass-ui blur budget to every screen. It follows PERFORMANCE.md → Measuring: (1) the budget audit, (2) main-thread work, and (3) render cost on a pinned emulator.

## Builds

| Build | Commit | What it is |
| --- | --- | --- |
| A | `0e181fa` | Before the pass: two full-width masked blur bands, effects at full input resolution, source always attached |
| B | `1be3848` | After the pass: gradient bands, `GlassInputScale`, one switchable source |
| C | `1be3848` | B with blur switched off (`blur=off`, the same as Reduce transparency) |

All three are the `preview` build type: R8, debug signing, `profileable`, package `dev.camilo.st2mode.preview`. Each was compiled with `cmd package compile -m speed -f` after install.

## 1. Budget audit

**Code**
- Each screen has exactly one `hazeSource`, the scaffold's content slot, attached only while `backdrop.blurEnabled` is true.
- `hazeEffect` appears only in `GlassSurface`, always with `inputScale = GlassInputScale` (`Fixed(.16f)`).
- There is no `HazeProgressive`, and no effect sits inside a list item or card.
- Both edge bands are gradients.

**Glass effect test** (`GlassBudgetTest`, 7/7 passed on the emulator below):

| Capture | Effects | Summed effect area | Controls |
| --- | --- | --- | --- |
| Home, top | 3 | 36,128 dp² | brand 132×52, settings 52×52, dock 320×83 |
| Home, scrolled | 3 | 40,262 dp² | brand 211×52 (shows the device name), settings 52×52, dock 320×83 |
| Home, short window | 2 | 9,568 dp² | brand, settings; the dock is inline and solid |
| Settings, top | 2 | 7,540 dp² | back 52×52, title 93×52 |
| Settings, scrolled | 2 | 7,540 dp² | back, title |
| Home / Settings, blur off | 0 | 0 | no source, every control solid |

The mode dock is 320 of 360 dp (89 %) wide. It is the recorded width override in [android-design.md](../android-design.md#overrides) and the only effect the test allows past 85 % of the window width. Before the pass, each screen also carried two window-wide band effects: on this 360×800 dp window, the top band alone was about 92 dp tall, roughly 33,000 dp² on Home.

## 2. Main-thread work

Before the pass, Home read the continuous collapse fraction in composition, so every scrolled frame recomposed the whole screen. Composition now reads only threshold flags (header label swap, pulse pause, dock contraction). The frame data agrees: the median `IntendedVsync`→`SyncQueued` interval (UI thread plus scheduling) roughly halved on Home.

## 3. Render cost

**Setup**
- **Emulator:** version 37.2.12.0; AVD `Lean_Android_API_35_Glass` (API 35, 720×1600, 320 dpi, 60 Hz).
- **Launch:** cold-booted with `-no-snapshot-load -gpu swiftshader`.
- **Renderer:** `Android Emulator OpenGL ES Translator (Google SwiftShader)`, OpenGL ES 3.0 SwiftShader 4.0.0.1.
- **Host:** shared with other projects, but nothing else ran during the captures.

**Method**
- Each gesture is a 650 ms `input swipe` from the top of the list, followed by `dumpsys gfxinfo framestats`. Only rows with `Flags` 0 count.
- One warm-up gesture per process is excluded.
- Settings ran in the order A, B, C, C, B, A, with 6 gestures each (12 per build). Home in its setup state ran A, B, C once (6 per build).
- The scripts are in `scripts/glass-frames/` and the raw results sit next to this file.
- Values are the median with the min–max of repeated runs. "Render" is the median `IssueDrawCommandsStart`→`FrameCompleted` interval; "UI" is the median `IntendedVsync`→`SyncQueued` interval.

### Settings (2 effects)

| Build | Frames per gesture | Missed deadlines | p95 frame | Render | UI | Slow draw |
| --- | --- | --- | --- | --- | --- | --- |
| A | 18 (14–28) | 78 % (63–89) | 134 ms (118–192) | 39.8 ms (32.2–50.1) | 25.6 ms (19.1–29.8) | 13.5 (11–22) |
| B | 34.5 (20–37) | 62 % (59–66) | 101 ms (85–111) | 32.8 ms (28.3–34.1) | 14.9 ms (11.4–20.5) | 20.5 (11–23) |
| C | 35 (21–37) | 62 % (46–68) | 100 ms (85–118) | 31.2 ms (25.8–35.1) | 12.8 ms (6.7–18.5) | 18 (11–25) |

### Home, setup state (3 effects)

| Build | Frames per gesture | Missed deadlines | p95 frame | Render | UI | Slow draw |
| --- | --- | --- | --- | --- | --- | --- |
| A | 14 (14–15) | 96 % (86–100) | 189 ms (184–230) | 53.2 ms (49.2–56.5) | 45.7 ms (40.2–49.8) | 13.5 (12–15) |
| B | 22 (21–22) | 64 % (62–81) | 117 ms (117–144) | 33.0 ms (30.7–40.8) | 22.2 ms (16.5–26.8) | 14 (13–17) |
| C | 24 (21–25) | 61 % (57–79) | 104 ms (98–167) | 30.1 ms (27.4–33.6) | 18.2 ms (11.4–19.6) | 14.5 (12–19) |

**Reading**
- **No regression.** On Home, B's render and UI medians lie below A's whole spread. On Settings, B's p95 and UI medians lie below A's spread, and its render median sits at the low edge of A's.
- **More frames per gesture.** B draws about twice as many frames in each gesture, so its raw counts of missed deadlines and slow draws are higher even though the missed share fell.
- **Remaining glass cost is inconclusive.** B (blur on) and C (blur off) cannot be told apart beyond the spread on either screen, with render medians 1.6–2.9 ms apart. Steps 1 and 2 carry the verdict there.
- **Absolute numbers mean nothing for phones.** SwiftShader misses most deadlines at any setting.

## Visual review

These captures were taken on the same emulator with sample data, and every image was viewed:
- Home and Settings, dark and light, at the top and scrolled
- Home scrolled with blur off
- Home and Settings at font scale 2.0

**Passed**
- Content under the header and dock reads as soft colour.
- The rims show in both themes.
- The bands soften content near the edges.
- The dock expands at the list end.
- Blur off draws opaque capsules.

**Pre-existing issue, unchanged by this pass:** at font scale 2.0 the dock's "Transparency" label clips to "Transparenc". The label-fitting search stops at 8 sp, which still scales with the font.
