# Market Vision AI

An Android shopping assistant for the Israeli market. Phase 1 includes on-device barcode recognition, official branch price comparisons, Open Food Facts product details and a green HUD simulator. Add up to four products to compare their published prices. **Live product HUD** overlays labels for up to two visible barcodes in the phone camera preview.

## Run the backend

From the project root with Python 3.13:

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r backend/requirements.txt
.\.venv\Scripts\python.exe -m backend.ingest shufersal 1 2
.\.venv\Scripts\python.exe -m backend.ingest carrefour 2 4 89 116 128
.\.venv\Scripts\python.exe -m uvicorn backend.main:app --host 127.0.0.1 --port 8765 --no-access-log
```

Repeat the import commands to refresh the seven pilot branches in Tel Aviv, Jerusalem and Ashkelon. The importer reads full retailer snapshots. Intra-day changes and specials can appear at the retailer before they appear here. The app shows the file publication time and retailer item change time separately.

| Optional server variable | Purpose |
| --- | --- |
| `MARKET_DB` | Alternate SQLite path. Pass the same path to the importer with `--db`. |
| `MARKET_OFF_USER_AGENT` | Open Food Facts user agent in `AppName/Version (contact email)` format. Set before public deployment. |
| `CHEAPERSAL_API_KEY` | Server-only optional key. Enables Cheapersal with official snapshots as fallback. |

## Run Android on Pixel 7 Pro

Use JDK 17 and Android SDK Platform 35. In a second terminal:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
adb devices -l
adb -s EMULATOR_SERIAL emu avd name
adb -s EMULATOR_SERIAL shell pm list users
adb -s EMULATOR_SERIAL install --user 0 -r app/build/outputs/apk/debug/app-debug.apk
adb -s EMULATOR_SERIAL shell am start --user 0 -W -n dev.marketvision.app/.MainActivity
```

Confirm the serial belongs to **Pixel_7_Pro** and verify user 0 before installing. The debug build defaults to the emulator host alias `10.0.2.2:8765`. Set `-PmarketApiUrl=https://your-market-api.example` for a different backend. A release build requires a configured HTTPS endpoint for lookup.

- Open **Live product HUD** and aim at visible packaging barcodes. Tap a moving price label for full details. This preview needs the barcode in view and uses the phone camera.
- Try barcode `72940754` and choose **תל אביב** (Tel Aviv) to see branch comparison and unit prices when available.
- Try `7290000072753` or `3017620422003` for additional product lookups.
- On Android 13 and later, use the app's language setting for English, Hebrew, Arabic or Russian. Older versions follow the system locale.
- Run `python -m unittest backend.test_market` for deterministic backend checks.

The app sends a barcode, selected city and UI language to the backend. Images stay on the device. Check the packaging for current ingredients and allergens.

## Phase 1 verification on 28 November 2026

- Android debug and unsigned release builds passed. Debug lint reported zero errors and a Gradle upgrade advisory. Five backend tests passed.
- On the Pixel 7 Pro emulator, the app rejected an invalid check digit, decoded an EAN-13 from a selected photo, rendered the virtual camera preview, displayed Open Food Facts ingredients and nutrition, and compared two products. English, Hebrew, Arabic and Russian rendered with the expected layout direction.
- The live pilot offered three Tel Aviv prices for barcode `72940754`, including ₪3.40 and ₪3.60 from official Carrefour and Shufersal files. The test verified file dates, source labels, city filtering, per-litre prices and the displayed ₪0.20 difference.
- The authenticated Cheapersal route needs an API key. See the sections below for later live-camera and Rokid checks.

## Live HUD verification

The Pixel 7 Pro virtual camera saw two distinct EAN-13 targets in one scene. Both price labels moved as the camera changed angle and cleared when the camera turned away. Tapping a label opened sourced branch prices. The single barcode camera mode also recognized a target and opened the product. Three Android unit tests cover anchor movement, expiry, GTIN aliases and label placement. Actual Rokid optics and package tracking with the barcode turned away still need validation.

## RV101 hardware probe

`glasses-probe` is a separate calibration APK for the display-equipped Rokid Glasses RV101. Build it with `.\gradlew.bat :glasses-probe:assembleDebug :glasses-probe:lintDebug`. It draws five alignment marks, reports the Android viewport, and measures frame size, callback rate and first-frame delay after **Start camera test**. It closes each frame without recording or transmitting it. The frame rate measures delivered callbacks during the probe.

Open **Settings** to adjust **Display position**. **Up**, **Down** and **Center** apply immediately, and **Done** returns to the camera controls. Directional keys adjust the position while the setting is open. The probe controls start 6% higher and can move up to 12% in either direction from center. The choice is saved on the glasses.

For a barcode test, position one EAN-13, EAN-8 or UPC-A product barcode in view and select **Scan barcode**. The HUD shows the first code confirmed in two consecutive analysis results, elapsed time from the first camera frame to that read, frame size and frames analyzed per second. Select **Stop scanning** between products to take a fresh measurement. The decoder is bundled for on-device use and the probe APK has no Internet permission. The Pixel 7 Pro virtual camera decoded a known EAN-13 in this mode. It displayed no code with the target out of sight, cleared the read on restart, and released the camera on stop and exit. The RV101 wearer confirmed a correct retail barcode read. Wearable barcode throughput remains to be measured.

Version 0.4.0 adds **Follow label**. At your usual shopping distance, line up the center of one visible barcode with each of the three green crosses and select **Set point** each time. Keep the same barcode and distance. After alignment, a green dot marks the barcode and a short leader line connects it to the barcode number. Move the product left, right and up to check the alignment. The marker disappears when the barcode is lost. Select **Recalibrate** if the dot is offset or you want to test at a different distance. The lens calibration is saved independently of the display-position setting. This probe uses the barcode number to test placement. Sourced price labels and tracking packaging with the code hidden are later steps.

At a 480 × 398 viewport on the Pixel 7 Pro emulator, a barcode from the virtual camera completed the three-point calibration. The rendered label moved right and up as the view changed, cleared when the barcode left view, and returned after relaunch using the saved calibration. **Scan barcode** also decoded the target after leaving **Follow label**.

The Pixel 7 Pro emulator verified the 480 × 398 layout, 640 × 480 frame delivery, and camera release on manual stop and when leaving the app. Build and lint checks passed. Hi Rokid reported RV101 firmware `1.29.013`. The wearer reported a first frame and **640 × 480 at 24.9 FPS** on the physical RV101. This is the frame callback rate measured by the calibration probe. The wearer confirmed all five marks are visible in both lenses and asked for a higher position. Optical error and motion latency for **Follow label** still need a physical RV101 check.

[Architecture](docs/ARCHITECTURE.md) · [Source and device research](docs/RESEARCH.md) · [Roadmap](docs/ROADMAP.md)
