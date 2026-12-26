# Arch

A minimal Android launcher built framework-only — no AndroidX, no Compose, no
image library, no Gradle. One activity, one grid, a search box.

Written for and measured on a Samsung Galaxy A03s (SM-A037F, 3.8 GB RAM,
Android 13 / One UI Core 5.1). It should run on any Android 13+ device, but
every number below was taken on that one phone.

APK: 20.5 KB. Package: `dev.skrez.minilaunch` — the app is named Arch; the
package id is from an earlier name and is kept so existing installs upgrade
in place.

## Measured against One UI Home

Both force-stopped, then cold-started and sampled on the same boot. PSS in KB,
from `dumpsys meminfo` (the **PSS** section — note that `dumpsys` prints "Total
RSS by process" *above* "Total PSS by process", which is easy to misread):

| after start | Arch | One UI Home |
|---|---|---|
| 5s | 39,597 | 134,614 |
| 10s | 38,857 | 73,773 |
| 20s | 38,801 | 73,489 |
| **30s (settled)** | **38,769** | **73,393** |

Settled: **47% lower, about 35 MB freed.** Arch also reaches its steady state
in ~5s against One UI Home's ~10s.

Cold-start peak is deliberately left out of that table. It lands anywhere
between 118 MB and 144 MB depending on when you sample — two runs of the *same
build* 200 ms apart gave 143.7 MB and 117.8 MB. Most of it is `.apk mmap`
private-clean pages, which are file-backed and reclaimable, and it drops to
~550 KB within 30 seconds. Quoting a peak figure for a launcher is close to
meaningless.

## Why it is cheaper on this phone

1. **No widget host.** The phone had zero widgets placed, so `AppWidgetHost` is
   omitted entirely. That also skips enumerating the ~101 installed widget
   providers at startup.
2. **No wallpaper surface.** `windowShowWallpaper=false` in the theme. The
   launcher paints a solid colour, so no wallpaper bitmap is composited. This
   is the single biggest line item — One UI Home holds roughly 32 MB of EGL
   texture for the wallpaper.
3. **Icons rasterised once, lazily.** Each icon is drawn a single time into a
   bitmap at exactly the grid size (52dp at 300dpi) and held in an `LruCache`.
   A background worker rasterises only cells that scroll into view.

## What the tuning pass actually bought

Honest accounting, because the obvious-sounding change was not the one that
paid. Fair A/B: cold start, browse the whole list, settle 30s.

| | eager icons | lazy + scroll tuning |
|---|---|---|
| TOTAL PSS | 44,253 K | 39,229 K |
| Native Heap | 12,248 K | 12,120 K |
| Graphics | 22,648 K | 17,739 K |

The entire 11% win is **GPU memory**, and it comes from four lines of scroll
configuration — `setScrollingCacheEnabled(false)`,
`setAnimationCacheEnabled(false)`, `OVER_SCROLL_NEVER`,
`setSmoothScrollbarEnabled(false)`. Native heap is unchanged, so the lazy icon
pipeline contributes nothing to settled memory. It still earns its place for
not spending two seconds of CPU on 76 icons at startup, but not for the reason
it was written.

Frame stats, 6 full-speed flings each (`dumpsys gfxinfo`):

| | before | after |
|---|---|---|
| Janky frames | 2.67% | 2.97% |
| 50th percentile | 14 ms | 12 ms |
| 90th | 19 ms | 17 ms |
| 99th | 27 ms | 26 ms |
| Slow draw commands | 9 | 3 |
| Slow bitmap uploads | 2 | 0 |

Frames got cheaper to draw. **Jank did not improve** — the difference is noise.
It was not janky to begin with, so there was nothing there to fix.

Cold launch time was unchanged either way: 482 ms before, 462–507 ms after.

## Switching between launchers

**The Arch icon in your other launcher's app list.** Arch installs a second,
translucent activity that does nothing but open the system Home-app picker and
exit. It appears as a normal app icon in One UI Home (and any other launcher),
which is how you get back.

**The "Switch" button** in the top-right of Arch itself does the same thing.

To set a default: Settings → Apps → Choose default apps → Home app.

Reinstalling the APK clears the default-home setting, so you have to pick Arch
again after an update.

## Building

```
powershell -ExecutionPolicy Bypass -File build.ps1
```

Needs only JDK 17 and `android-sdk/build-tools/36.1.0`. The script runs
aapt2 → javac → d8 → zipalign → apksigner. A debug keystore is generated at
`~/.android/debug.keystore` on first run. Edit the `$SDK` path at the top if
yours is elsewhere.

Install:

```
adb install -r build\minilaunch.apk
```

### Signing

If `~/.android/arch-release.jks` exists, with its password in
`~/.android/arch-release.pass.txt`, the script signs with that key. Neither
file is in this repo and neither should ever be.

Without them it falls back to the SDK's debug key. That is fine for installing
on your own device, but a debug-signed APK proves nothing about who built it —
the key is on every machine with the Android SDK.

## Uninstalling

```
adb uninstall dev.skrez.minilaunch
```

One UI Home is a system app and is never touched, so it stays as the fallback.
If Arch is removed or crashes, Android reverts to it on its own — there is no
state in which the phone is left without a home screen.

## What it does not do

No folders, no home-screen pages, no widgets, no icon packs, no badge counts,
no dock, no clock, no work-profile support, no Google Discover panel.
Long-press an icon for its App info screen. That is the whole feature set.

## Known rough edges

- Back button is a deliberate no-op while on the home screen.
- The app list reloads in full on any package install or removal. With 76 apps
  that takes well under a second, so it was not worth making incremental.
- The launcher icon is a plain vector, not an adaptive icon, so it keeps its
  square edges where other icons get the system's rounded mask.

## License

Licensed under the [Apache License 2.0](LICENSE). Copyright 2026 Saiful Kabir Reza.
If you share this project or something built from it, keep the [NOTICE](NOTICE) file, which credits the author.
