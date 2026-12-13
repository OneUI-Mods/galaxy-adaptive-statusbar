# Galaxy Adaptive Bar

Installation requires Android 15 (API 35) or later.

[日本語](README.md) · English

A Vector module that keeps the Galaxy status bar readable against its background. Choose per-character coloring, per-part coloring, or automatic selection, or return to the normal status-bar appearance.

## Automatic startup after boot

You can turn automatic startup on or off in the **About** tab. It defaults to on and keeps your previous choice. Only the features you selected resume at startup. Your master switch, permissions, and lock screen restrictions stay the same. If automatic startup is off, your settings still apply when you open a supported app.

## First unlock after boot

Your settings take effect the first time you unlock your phone after a restart. You do not need to set anything up again when you lock the screen.

## Features

- Use the master switch at the top of **Colors** or **Adjustments** to turn adaptive colors and all adjustments on or off together. Both tabs show the same setting immediately.
- Choose **Per character**, **Per part**, or **Automatic** under coloring granularity. Per-part mode gives the date and time their own uniform colors, even when they share one display area. Automatic mode normally keeps each part uniform and switches only portions that become more readable with per-character coloring. It waits for the background to settle before returning to whole parts, reducing repeated changes while moving a map or photo. The default remains per-character coloring; setting changes apply immediately.
- Automatic black/white colors, adjustable fade duration, refresh rate, and background-analysis method.
- Follow One UI Home's app opening, closing, and recent-app transitions, including gesture reversals.
- Independently enable coloring for the clock, notifications, connectivity indicators, and battery.
- On Android 16 or later, go to **Adjustments** → **Battery display** to choose icon-only mode separately for the status bar (home, apps, and lock screen) and the quick panel. For example, turn on **Status bar: icon only** and leave **Quick panel: icon only** off to see the percentage only when you pull down the quick panel or notification shade. Charging and power-saving icons appear in the center of the gauge.
- The battery percentage and icons inside the gauge adjust to both the background and the fill color for better contrast.
- Color the notification-overflow dot using the notification-icon setting.
- Color Android 17's network-speed indicator and adjust the spacing between its number and unit.
- On Android 17, move the right-side icons alongside camera/microphone indicators. Preserve the original indicator transformation while making the circular green dot slightly larger, with an option to fall back to the stock layout when space is insufficient. Icons also move smoothly when the usage indicator becomes a green dot.
- Stop capture while the screen is off or locked; per-target crash protection and restoration after startup.
- Material 3 settings and a searchable license list.

## Requirements

Android 15 / One UI 7 supports notification icon repair (letters or monochrome) in SystemUI. Adaptive colors and launcher integration require Android 16 or later.

You need a rooted Galaxy device and Vector with libxposed API 102 support. Available features may vary between SystemUI and One UI Home.

## Installation and updates

1. Install the signed release APK from [Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases). Updates to the same package install in place and preserve settings.
2. Enable the module in Vector and select SystemUI and One UI Home as targets.
3. Reload the target processes after initial installation or an APK update. [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) can reload SystemUI. Depending on the reload method, you may need to unlock the phone afterward.
4. Turn on **Enable Galaxy Adaptive Bar** at the top of **Colors** or **Adjustments**, then choose the features you want. On One UI 7, use **Colors**. Ordinary setting changes do not require a reload.

## Limitations and disabling

When capture becomes expensive, the module automatically lengthens its update interval. The configured rate is an upper limit: under load, colors may update more slowly to reduce interference with screen rendering.

Validation focuses on portrait orientation and a single display. Landscape, split screen, DeX, and every Home Up effect are not guaranteed. A clock format whose date/time boundaries cannot be identified is treated as one part. Protected screens and backgrounds that cannot be analyzed use stock colors. Background images are saved only when diagnostic saving is explicitly enabled.

Turn off **Enable Galaxy Adaptive Bar** to restore the stock status bar. Your individual settings are preserved. To disable the module completely, turn it off in Vector and reload the target processes.

Repeated crashes activate per-target crash protection. Background ANRs are excluded to avoid false positives, protection resets automatically on version changes, and you can manually clear protection in the app after resolving the cause.

## Development and licenses

Build instructions, architecture, and verification are in the [developer guide (Japanese)](docs/development.md). Report problems through [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues), including the device, OS and target-app versions, and reproduction steps.

See [LICENSE](LICENSE) for the app's license and the in-app or bundled third-party notices for dependencies. This is not an official Samsung app.

[OneUI Mods app catalog](https://github.com/OneUI-Mods)

### Charging animation (Android 17)

Enable **Keep the status bar visible during charging animation** under **Adjustments** to show the clock, notifications, and connectivity indicators while preserving the original charging animation. Neighboring icons move left with the enlarged battery indicator and return as it shrinks. The return to the normal battery matches position and size, with a smooth fade handing over the percentage display. This option defaults to ON; changes apply from the next charging animation.

## Compatibility after updates

After an update, open this module once to finish setup, then reopen the updated app. No other OneUI Mods app is required. Some features may become unavailable after an OS or app update.

[Build environment / ビルド環境](docs/build-environment.md)
