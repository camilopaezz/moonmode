# Android UI

MoonMode follows the android-glass-ui system: Material 3 Expressive content with a floating Liquid Glass control layer. Bundled Adwaita Sans is the interface font, and layouts are edge to edge. This document records behaviour and MoonMode's overrides of that system.

## Primitives

The shared primitives live in `app/src/main/java/dev/camilo/st2mode/ui/common`.

- `FloatingControls.kt`: `FloatingScaffold` (the content slot is the only `hazeSource`), `rememberGlassBackdrop` (the blur switch), `ScrollEdgeBand`, `GlassSurface` (the single glass surface for every control), `FloatingScreenHeader` (split header), `GlassInputScale`, the `GlassEffectKey` and `GlassSourceKey` test markers, `ControlTags`, layout and motion constants, `rememberCompactWindow`, and `rememberReducedMotion`.
- `SegmentedGroup.kt`: `SectionLabel`, `SegmentedGroup`, `SegmentedRow`, and `segmentShape`.
- `Transitions.kt`: `screenTransform` (Home ↔ Tuning or Settings), `valueSwap`, `heroSwap`, `contentEnter`/`contentExit`, and `predictiveBackPreview`, with their named constants.

Blur uses `dev.chrisbanes.haze` 1.6.10. `MaterialExpressiveTheme` (material3 1.5.0-alpha02) supplies the motion scheme. Theme shapes range from 12 to 32 dp.

## Blur budget

Each screen spends at most one blur source and three effects. The latest measurement is [performance/2026-12-15-glass-budget.md](performance/2026-12-15-glass-budget.md), with its capture scripts in `scripts/glass-frames/`.

- **Switch**: `rememberGlassBackdrop` creates the scaffold's `HazeState` with `blurEnabled` = API 31+ (always true, since minSdk is 31) and not Reduce transparency. The theme provides the setting as `LocalGlassBlurAllowed`. Nothing sets `blurEnabled` on an effect.
- **Source**: the scaffold's content slot, attached only while blur is on. With blur off the screen has no source and every `GlassSurface` draws its solid `surfaceContainerHigh` fill with no effect attached.
- **Effects**: each `GlassSurface` blurs at 20 dp with `GlassInputScale` (`HazeInputScale.Fixed(.16f)`) and a remembered, static style. Home has three (brand capsule, settings circle, mode dock); Tuning and Settings have two each (back circle, title capsule). The inline dock in short windows is solid.
- **Edges**: both scroll-edge bands are a cached `surface` gradient (opaque, 90 % halfway, transparent) without blur. They fade in the draw layer and leave composition when hidden.
- **Motion behind glass**: the connecting dot's pulse pauses once the status row scrolls under the header.
- **Main thread**: Home reads only threshold flags (header label swap, pulse pause, dock contraction) in composition; the large title's fade reads the scroll in its graphics layer.
- **Transitions**: while Home and a pushed screen cross on the shared axis, each screen keeps its own source and effects for the length of the transition.
- **Build**: release builds run R8 with resource shrinking, and ProfileInstaller installs the Compose libraries' baseline profiles.

## Theme

System, Light, and Dark are inline radio rows in Settings. Wallpaper colors are on by default. With them off, the app uses a complete tonal-spot fallback scheme generated from the brand purple `#5B4B8A`, with every container role defined. The widget follows Android's theme and wallpaper colors, not the in-app preferences.

## Home

The header uses the split shape. A glass brand capsule sits at the start and a 52 dp settings circle at the end. The selected device name is the expanded large title (`displaySmall`). It scrolls with the content and fades out by 45% collapse. After 60% collapse, the brand capsule crossfades to the device name. Below the title are the connection status (dot plus `bodyLarge`), and either Connect (filled) or Disconnect/Cancel (outlined).

Connection failures show a `tertiaryContainer` callout card with an icon, a `titleMedium` heading, recovery advice, and a Retry or Allow Bluetooth action. The mode pictogram is the hero: 120 dp, with the mode name in `headlineLarge`. A cached reading is dimmed and labelled "Last known, not live". Endpoint confirmation is a segmented group of clickable rows. While connected, a single Tuning row sits under the mode sign: a segmented row with an equalizer icon, the current EQ set as its supporting line, and a chevron. It opens the Tuning page. Earbud features live one level below Home, never on it, so Home stays the mode control. The row is content, with no glass, and expands and fades in like the other content.

The three modes sit in a centered glass bottom dock: a pill track with 6 dp padding, 4 dp gaps, and pill segments. The live mode is a `secondaryContainer` segment with radio-button semantics. Cached modes never select a segment. Labels shrink to fit, like the widget, so all three icons stay aligned. Scrolling down past 10 dp hides the labels; scrolling up or reaching either end shows them again. Touch exploration and disabled animations keep labels visible and stop the status-dot pulse; the pulse also pauses while the status row is under the header. In windows shorter than 480 dp, or with less than 360 dp of effective height after font scaling, the dock joins the end of the content with a solid tonal fill, 32 dp outer corners, and 28 dp segment corners. Content scrolls behind the header and dock with scrollable padding, and scroll-edge bands soften it when it can scroll past either edge.

## Tuning

Tuning uses the same split floating header and list as Settings. One section, EQ preset, is a segmented group of radio rows: Dusk DSP first with a "Recommended · by 13jaysan" supporting line that credits the profile's author, then the earbuds' own presets in the official app's order (Reference, Bass+, Bass−). The selected row is the set the earbuds last reported, so nothing is selected until the first report arrives. While not connected the rows are disabled and nothing is selected.

## Settings

Settings uses the split floating header (back circle and title capsule) over a list that scrolls behind it. Every section is a segmented group of `surfaceContainer` rows with 24 dp leading icons. Sections are earbuds (radio rows plus reset), connection, widget (refresh toggle plus setup help), appearance (theme radios, then a group with the wallpaper-colors and Reduce transparency toggles), and help (permission, Bluetooth settings, licenses, version). Selected radio rows use `secondaryContainer`. Reset confirmation, widget help, and licenses open Material dialogs.

## Motion

Every transition takes its specs from `MaterialTheme.motionScheme`: spatial specs for size and position, effects specs for alpha and color. The transforms live in `Transitions.kt`.

- **Screens**: Home is the root and Tuning and Settings each sit one level below it, so navigation never goes deeper than one push. Home ↔ Tuning or Settings slide along a shared X axis by an eighth of the width while crossfading. Leaving a pushed screen, it also recedes to 94 %. The screens sit on a `surfaceContainerHighest` backdrop, so the light window background never shows through.
- **Predictive back**: while the back swipe is in progress, the pushed screen scales down by up to 10 %, moves away from the swiped edge, and rounds its corners to 28 dp. Releasing the swipe plays the backward screen transition from that point; cancelling it springs back. `android:enableOnBackInvokedCallback` is on.
- **Values**: the device name, connection status, button label, and hero caption rise in by a third of their height as the old value fades. The container resizes on the spatial spec.
- **Hero**: a new mode's pictogram and name grow in from 85 % scale. Going from live to cached dims the pictogram without swapping it.
- **Content**: the error callout, the Connect/Disconnect button, and the endpoint group expand and fade in, and shrink and fade out.
- **Selection**: one `secondaryContainer` pill slides between dock segments on the spatial spec. It appears in place when a live reading arrives and fades out when the reading is lost. Settings rows animate a selection fraction rather than their colors, so a theme change recolors them in step with the page. The status dot fills when connected and empties when disconnected.
- **Theme**: changing the theme or wallpaper colors blends the whole color scheme over the slow effects spec instead of cutting to the new colors.

Android's animator duration scale governs all of these, so setting it to off removes them.

## Widget

Launcher widgets cannot blur, so the widget is the solid glass state: an opaque `surfaceContainerHigh` panel inside a 1 dp lit rim (highlight at the top, outline-variant at 25% at the bottom), with no shadow. The three modes are pill segments 4 dp apart, as in the app's dock. The last confirmed mode is a `secondaryContainer` pill. Labels use Adwaita Sans Medium and the caption uses Adwaita Sans Regular in `onSurfaceVariant`. Android 14+ uses the system's container roles; Android 12–13 uses the nearest system palette tones. Colors live in the `widget_colors.xml` resources. `scripts/check-material-you.py` compares the panel fill against the system palette.

## Launcher icon

The adaptive icon shows the two layers. The background layer is the content: a night sky that fades from the brand purple to near black. The foreground layer is one glass lens, 52 of 108 units across, holding the dot-matrix M from the wordmark. Behind the glass is a soft crescent moon, lit on its lower-left edge. Over it sits the dark `surfaceContainerHigh` tint at 60 %, and a 1 dp lit rim edges the lens. The themed (monochrome) layer is the M alone. Debug and preview builds (`app/src/debug/res`, `app/src/preview/res`) turn the sky green or blue and shrink the lens above a white band that reads DEBUG or PREVIEW; the band is cut into the themed layer too. `assets/icon.svg` is generated from the two drawables and previews them in a 24-unit rounded square.

## Overrides

- **Brand wordmark**: keeps the Doto ExtraBold dot-matrix face at the system's 22/28 sp size, with 0 sp tracking, because negative tracking merges the dots. All other text uses Adwaita Sans.
- **Status pulse**: `StatusPulseSpec`, a 1200 ms reversing tween for the connecting dot. The motion scheme has no repeating spec.
- **Widget corners**: follow the launcher's `system_app_widget_background_radius` instead of the 32 dp panel corner, so the widget matches neighbouring widgets.
- **Widget rim**: XML gradients cannot mix system colors, so the rim uses fixed translucent colors in `widget_colors.xml`.
- **Predictive back preview**: follows Material's in-app back guidance (90 % scale, edge drift, 28 dp corners), which the glass system does not cover.
- **Launcher icon colors**: launcher icons cannot read the color scheme, so the icon uses fixed brand tones from the dark fallback palette. Vector drawables cannot blur, so eight translucent crescents of varying width stand in for the blurred moon.
- **Mode dock labels**: shrink from `labelLarge` down to 8 sp so the three labels fit on one line, matching the widget.
- **Mode dock width**: the dock fills the width between the 20 dp gutters, not a content-sized pill, so the three segments line up with the widget's. Its effect is the only one wider than 85 % of the window; `GlassBudgetTest` lists it by tag, and the [blur measurement](performance/2026-12-15-glass-budget.md) covers it.

## Review

Debug and preview builds include `SampleActivity` (`app/src/review`), which renders labelled sample states without Bluetooth:

```sh
adb shell am start -n dev.camilo.st2mode.dev/dev.camilo.st2mode.SampleActivity \
  --es screen home --es state connected --es theme dark
```

Or open `moonmode-sample://sample?screen=home&state=connected&theme=dark`. `screen` is `home` or `settings`; `state` is `connected`, `cached`, `error`, or `setup`; `theme` is `light` or `dark`. Adding `widget=off|anc|transparency` saves that mode as the widget's last-known mode and refreshes widgets, and `blur=off` draws every control solid.

The preview build (`./gradlew :app:assemblePreview`, package `dev.camilo.st2mode.preview`) is the release build with debug signing, `profileable`, and the sample screens, for frame measurements.

The glass effect test checks the blur budget on every screen, at the top and scrolled, with blur on and off:

```sh
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=dev.camilo.st2mode.ui.GlassBudgetTest
```
