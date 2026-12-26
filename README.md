# BLOOD // LAUNCHER

A fluid, sharp brutalist / Nothing-inspired terminal Android launcher written in **[Blood](https://github.com/anomalyco/blood)** (`pkg/ui/android`, custom C23 **Vulkan 1.1** renderer) with a razor-thin Java `BloodView` shell.

## Features
- **0px sharp brutalist geometry** — hits Blood's Vulkan AABB fast path (no rounded-corner SDF overhead), 1px hairline borders, Blood OKLCH dark palette + crimson accent.
- **120 Hz adaptive motion** — spring-animated app drawer, instant search, long-press action sheet, tile press scale, and native Android `StretchEffect` overscroll.
- **Live Wallpaper or OLED Pure Black** — translucent dark smoked cards over your system wallpaper (`SurfaceMode.TRANSLUCENT` + `Blending.SRGB`), or toggle `:oled` for pitch-black OLED + subtle technical drafting grid.
- **Dot-Matrix Clock & Telemetry** — custom 5×7 square-pixel Vulkan canvas clock, 10-block segmented battery meter, and live free RAM bar (zero idle polling).
- **App Drawer + A–Z Scrubber Rail** — swipe up anywhere on Home, toggle `[GRID | LIST]`, drag along the right-edge A–Z rail with haptic ticks and floating crimson letter HUD.
- **Instant Fuzzy Search + Terminal Commands** — type to filter + hit Search/Enter to launch top hit, or run `:cfg`, `:oled`, `:mono`, `:grid`, `:list`, `:ram`, `:sys`.
- **Long-Press Action Sheet** — hold any app tile to `PIN TO HOME`, `PIN TO DOCK`, open `APP INFO`, or `UNINSTALL`.
- **Zero-bloat Cloud APK Builds** — GitHub Actions compiles `libbloodlauncher.so` (`android-arm64`) and signs `blood-launcher.apk` using GitHub's pre-installed Android SDK & NDK.

## Local Checks & Tests (No Android SDK Required)
```sh
blood check
blood test launcher_core
```
