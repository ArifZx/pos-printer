# POS Printer

Native Android (Kotlin + Jetpack Compose) driver app for ESC/POS thermal printers, 58mm and 80mm.

## Features

- Print **text**, **PDF** and **images**
- Connections: **Bluetooth** (SPP, paired devices), **WiFi / LAN** (raw TCP, port 9100), **USB** (OTG)
- Paper: 58mm (384 dots) and 80mm (576 dots) at 203 dpi
- System print driver (`PrintService`): the printer shows up in the Android Print dialog of any app
- Share / Open-with target for `text/plain`, `application/pdf`, `image/*`
- Preview of the exact dots that will be printed
- English and Indonesian UI (`res/values`, `res/values-in`); follows system language, or switch in Settings
- Options: alignment, bold, text size, dithering, PDF margin crop, feed lines, auto cut

## Build

Requires JDK 17+ and Android SDK 36.

```sh
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Usage

1. Bluetooth: pair the printer in Android Bluetooth settings (PIN is usually `0000` or `1234`).
2. Open the app, tap the gear icon (Settings), pick paper width and the printer, then tap **Test print**.
3. Print from the main screen, or from other apps via Share or the system Print dialog
   (enable "POS Printer Driver" under Settings > Connected devices > Printing first).

## Code map

| File | Role |
| --- | --- |
| `EscPos.kt` | ESC/POS commands, 1-bit conversion (threshold / Floyd-Steinberg), `GS v 0` raster |
| `Render.kt` | Text, image and PDF pages to bitmaps at printer width |
| `Jobs.kt` | Builds complete print jobs as byte streams |
| `Printer.kt` | Bluetooth / TCP / USB transports |
| `PosPrintService.kt` | Android system print service |
| `PrinterConfig.kt` | Saved printer settings |
| `AppLocale.kt` | In-app language switch |
| `MainActivity.kt` | Compose UI |

## Notes

- Text containing only ASCII uses the printer's built-in font. Anything else is rendered as a bitmap,
  so any language works regardless of printer code pages.
- Some 80mm printers have a 512-dot head instead of 576. If the test print frame is cut off on the right,
  change `Paper.P80` in `PrinterConfig.kt`.
