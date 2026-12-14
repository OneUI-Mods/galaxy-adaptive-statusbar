# Galaxy Adaptive Bar

[日本語](README.md) · [English](README.en.md)

Galaxy Adaptive Bar is a Vector module that switches Galaxy status bar text and icons between black and white to keep them readable against changing backgrounds.

The redesigned settings screens keep all existing features and use a consistent Material 3 layout and color scheme. On Android 16 and later, you can find settings in the Colors, Display & motion, Status, and About tabs.

**Turn off “Enable Galaxy Adaptive Bar” at the top of any tab to restore the stock status bar.** Your choices are saved. Turn it back on to edit **Colors** and **Display & motion** again.

## Requirements

**v0.7.56 (versionCode 103)** requires Android 15 (minSdk 35) or later and targets Android 17 (targetSdk 37). You need a rooted 64-bit Galaxy device (`arm64-v8a`) and a version of Vector that supports libxposed API 102.

| System | Available features |
| --- | --- |
| Android 15 / One UI 7 | Notification icon repair. The three tabs are Colors, Status, and About. |
| Android 16 / One UI 8 | Adaptive colors, notification icon repair, battery percentage controls, and One UI Home animation support |
| Android 17 / One UI 9 | All Android 16 features, plus charging animation options, camera and microphone indicator motion, and network speed line spacing |

## Installation and updates

1. Install the signed release APK from [OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) or [GitHub Releases](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/releases). Install updates over the existing app to keep your settings.
2. Enable the module in Vector and select SystemUI and One UI Home. On One UI 7, select SystemUI only.
3. After installing or updating, open the app once and reload the selected apps. You can use [Galaxy Reload](https://github.com/OneUI-Mods/galaxy-reload) for SystemUI. You may need to unlock your phone afterward.
4. Turn on the master switch above the tabs. Ordinary setting changes take effect without a reload.

If a feature stops working after a system or app update, open Galaxy Adaptive Bar, wait for setup to finish, then reopen the affected app. No other OneUI Mods app is required.

## Colors

On One UI 7, choose **App name letters** or **Monochrome icon** here to repair notification icons. On Android 16 and later, this setting is under **Display & motion**.

On Android 16 and later, tap the preview to open test backgrounds. Try a white, black, split, or striped background and check the actual clock and icons at the top of the screen.

- **By character** is the default. Each character in the date and time adapts to the background behind it.
- **By part** gives the date and time one color each. If your clock format has no recognizable boundary, the whole display uses one color.
- **Auto** switches to individual character colors only where that improves readability. It returns to one color per part once the background settles.

Under **Items to color**, select the date and time, notification icons, network and status icons, or battery and percentage independently. The notification overflow dot follows the notification icon setting. The percentage and charging symbol adapt to both the background and the battery fill for better contrast.

Open **Advanced settings** to change the fade duration, maximum update rate, background analysis, and flicker reduction. The current values stay visible when you close the section. The experimental 30 Hz option increases system load and power use. Background sampling pauses when the screen is off or locked. Static backgrounds and power saving mode limit updates to 5 Hz. Updates may slow further under heavy load.

## Display & motion

### Battery

You can set icon-only mode separately for the status bar and quick panel. **To keep only the icon in the status bar and see the number when you pull down the panel, select “Status bar” only.** The summary below the choices shows the current setting.

- **Status bar** covers the home screen, apps, and lock screen.
- **Quick panel** covers the headers of the quick panel and notification shade.

Wherever you select icon-only mode, charging and power saving symbols appear in the center of the gauge. The percentage stays hidden even during the animation that plays when charging starts.

On Android 17, **Show the status bar during the charging animation** is on by default. The clock and notifications remain visible while nearby icons move with the expanding and shrinking battery. Changes apply to the next charging animation.

### Animations and motion

The status bar can follow One UI Home when opening or closing apps, entering Recents, or reversing a gesture. Home Up adjustments are supported.

On Android 17 in portrait, you can shift the icons on the right to make room for the camera and microphone indicators and slightly enlarge the green dot. If you turn off the fallback to the stock layout when space is tight, icons may overlap the clock or notifications.

### Icons and network speed

Choose how to repair notification icons. On Android 17, select **Network and status icons** in **Colors** to apply your preferred spacing between the network speed number and unit. Check the preview as you adjust it, or tap **Use standard spacing** to reset it.

## Status and troubleshooting

Check the module status and root access in **Status**. Open **Detailed status** to select and copy the report. On Android 16 and later, **Developer and testing tools** lets you open test backgrounds or alternate the clock between black and white. Background images are saved only when you turn on **Save diagnostic logs and background image**.

### Crash protection

Crash protection (CrashGuard) excludes background “Application Not Responding” (ANR) events from the crash count. When it detects an update to the module or a target app, it automatically resets protection for the affected app.

If the master switch is unavailable and shows a crash protection warning, resolve the cause before resetting protection under **Status → Crash protection**. Reloading requires root access. If the reset is pending, restart your phone. Turn the master switch back on once the reset is complete. To disable the module completely, turn it off in Vector and reload the selected apps.

### Compatibility and resource use

To handle differences between versions of SystemUI and One UI Home, Galaxy Adaptive Bar uses DexKit 2.3.0 to identify the required classes and methods dynamically. The module immediately detaches from auxiliary processes it does not target.

The release APK supports only `arm64-v8a`. To reduce APK size and DEX memory use, the build uses R8 to shrink code and resources, keeps language resources for the five supported languages, and excludes unnecessary metadata.

## About

### App settings

- **App language** can follow the system default or use one of five languages — Japanese, English, Spanish, Korean, or Simplified Chinese.
- **Theme** offers Auto, Light, and Dark. Auto follows your device settings.
- **Material You** is on by default on supported devices and applies dynamic colors from your wallpaper to the settings screens. The app uses the default blue theme when this option is off or your device does not support it.
- **Start automatically after device boot** is on by default and prepares your saved settings after the first unlock following a restart. If you turn it off, your settings still apply when a supported app opens. Your master switch, permissions, and lock screen restrictions stay the same.

### Licenses

Open **About → Licenses** to view the app’s [MIT license](LICENSE) and open-source libraries together in one full-screen view. Search the list by name, ID, license name, or version, then open an entry to copy the license text or copyright notices.

## Limitations and support

Galaxy Adaptive Bar works best on a single display in portrait. Landscape, split screen, DeX, and some Home Up effects may behave differently. Protected screens and backgrounds that cannot be analyzed use stock colors. System or app updates may affect compatibility.

Report problems in [Issues](https://github.com/OneUI-Mods/galaxy-adaptive-statusbar/issues) with your device model, OS and app versions, and steps to reproduce the problem.

Galaxy Adaptive Bar is not an official Samsung app.

[OneUI Mods app catalog](https://github.com/OneUI-Mods)
