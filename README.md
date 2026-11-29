# Market Vision AI

An Android shopping assistant for the Israeli market. Phase 1 includes on-device barcode recognition, official branch price comparisons, Open Food Facts product details and a green HUD simulator. Add up to four products to compare their published prices. **Live product HUD** overlays labels for up to two visible barcodes in the phone camera preview.

## The two apps

| App | Runs on | What it does |
| --- | --- | --- |
| Market Vision AI | Android phone | Pair glasses, choose the shopping area, scan products, read packaging, compare branches, manage baskets and price alerts, and see detailed results. |
| Market Vision · Rokid | Rokid RV101 | Open a live shopping view that looks for up to two products and keeps green name and price cards near their visual cues. Compare the products or use local voice where supported. |

The phone supplies the shopping area and language during pairing. The glasses use their own network connection to reach the same HTTPS backend. The label position is computed on the glasses, and price requests carry the barcode rather than the camera image. Cloud packaging analysis is an optional, separate phone feature. Device acceptance for this integrated build is pending.

For a physical pilot, build both APKs against the same configured HTTPS endpoint:

```powershell
.\gradlew.bat -PmarketApiUrl=https://your-market-api.example :app:assembleDebug :glasses-probe:assembleDebug
```

### Install the glasses app from Market Vision

1. Connect the RV101 to Hi Rokid once. Leave Bluetooth and phone Wi-Fi on. Phone-led installation requires Android 12 or later.
2. In **Market Vision AI → Rokid setup**, select **Install or update on glasses**. Approve Rokid's device-management prompt when it appears. The phone sends its bundled Market Vision APK, checks that the package is installed, and opens the setup screen in the lenses.
3. If the lenses show a ten-character code, enter it in **Rokid setup** to finish pairing for prices. Use **Apply current area and language** after changing either.

For later use, **Open on glasses** launches the installed wearable app from the phone. After camera permission is granted, the live view starts on launch. Hold up one or two products. Each detected region gets its own green box and shows the text read from the package while its catalog lookup runs. The detector uses object outlines when its model is available and packaging text regions as a fallback. Use **Details** for recognized text and product information, or **Compare** once two product identities are verified. Use **Pause** to stop the camera and reach diagnostics or the phone connection. **Settings → Recalibrate** can refine placement.

This route uses [Rokid's CXR-L SDK](https://developerdoc.rokid.com/sdk?lang=en). Hi Rokid supplies the authorized device link. Market Vision owns the installation flow, so the user skips the Toolbox and file picker. CXR-M is the documented direct-connect option and requires Rokid business access. An in-place update from phone build 0.3.2 was confirmed on an RV101, and the relaunched glasses app requested a pairing code from the local HTTPS backend.

The debug phone build embeds the signed APK produced by the glasses module in the same build. For a release phone build, pass `-PmarketRokidReleaseApk=C:/path/to/signed-glasses.apk` with a signed glasses APK built against the same HTTPS endpoint. Use the original glasses signing key for updates. A release phone build without a bundled APK can open a previously installed app and pair for prices.

If the Rokid install service refuses a connection, close any other glasses installer connected to Hi Rokid and retry from Market Vision. Each attempt obtains the current grant from Rokid, and a transient service-bind failure gets one retry. Updates use the signed in-place install path and retain the settings stored on the glasses.

### Pair physical devices with the local backend

The Rokid install uses a temporary connection for APK transfer. The glasses then need a route to the shared market server for their pairing code and prices. For development on a private LAN, connect the phone and glasses to the network that can reach the development computer. Substitute its private IPv4 address for `LAN_IP` in both commands.

```powershell
python -m pip install cryptography
python -m backend.lan_https LAN_IP
```

With the local server running, build the phone APK with the generated public CA to include the matching glasses APK.

```powershell
.\gradlew.bat :app:assembleDebug "-PmarketApiUrl=https://LAN_IP:8766" "-PmarketDebugCa=var/lan-https/LAN_IP/ca.pem"
```

The private keys stay in the ignored `var` directory. The debug apps trust the local CA only for the configured host. Release builds use system certificate authorities. A phone hotspot can provide connectivity when both devices can reach the same market server through it.

## Run the backend

From the project root with Python 3.13:

```powershell
python -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r backend/requirements.txt
.\.venv\Scripts\python.exe -m backend.ingest shufersal 1 2
.\.venv\Scripts\python.exe -m backend.ingest carrefour 4 89 116 128
.\.venv\Scripts\python.exe -m backend.ingest super-pharm 98
.\.venv\Scripts\python.exe -m uvicorn backend.main:app --host 127.0.0.1 --port 8765 --no-access-log
```

Repeat the import commands to refresh the covered branches. The importer reads full retailer snapshots and stores dated regular price changes. Super-Pharm and available Carrefour PromoFull snapshots add separately labelled terms. Intra-day changes can appear at the retailer before they appear here. The app shows the file publication time and retailer item change time separately.

All nine named retailers can go through the local official-file importer. Place one official `Stores` file and the chosen branch's `PriceFull` and optional `PromoFull` files in the directory, then pass the real publisher portal and branch ID. A local import requires filenames with publisher timestamps and validates chain and branch IDs before saving prices.

```powershell
python -m backend.ingest --from-directory .\var\official-drop --source https://url.publishedprices.co.il/ rami-levy 1
```

| Optional server variable | Purpose |
| --- | --- |
| `MARKET_DB` | Alternate SQLite path. Pass the same path to the importer with `--db`. |
| `MARKET_OFF_USER_AGENT` | Open Food Facts user agent in `AppName/Version (contact email)` format. Set before public deployment. |
| `CHEAPERSAL_API_KEY` | Server-only optional key. Enables Cheapersal with official snapshots as fallback. |
| `MARKET_BRANCH_COORDINATES` | Optional verified branch CSV with `branch_id,latitude,longitude,source_url`. Nearby prices use covered official branches within the selected radius. |
| `MARKET_VISION_PROVIDER`, `MARKET_VISION_MODEL` | Optional cloud analysis adapter. Choose `openai` or `gemini` and a vision-capable model. |
| `OPENAI_API_KEY` or `GEMINI_API_KEY` | Server-side credentials for the chosen provider. |
| `MARKET_VISION_ACCESS_TOKEN` | Private access credential for optional packaging analysis over HTTPS. Use a random secret of at least 32 characters. |
| `MARKET_BRAVE_SEARCH_KEY` | Optional server-side Brave Search API key. Enables source-linked product descriptions and structured publisher ratings when the wearer enables web search on the glasses. |

For a hosted pilot, provide HTTPS, request size limits and rate limits, including limits on pairing creation and cloud analysis. Keep temporary request bodies and authorization headers out of logs. Configure and refresh coordinates using verified branch sources before enabling radius searches. The phone can compare by city without location access. The local packaging reader uses Latin-script OCR. The optional AI route handles additional scripts or translation when a user explicitly sends a package photo and the provider is configured.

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

A filled green button shows the current focus. Swipe to move one button at a time, including between rows, then tap the temple to activate it. Unfocused buttons have a dark fill and green outline. Both app launchers show a green shopping basket.

Open **Settings** to adjust **Display position**. Swipe to **Up**, **Down** or **Center** and tap to apply. **Done** returns to the camera controls. The probe controls start 6% higher and can move up to 12% in either direction from center. The choice is saved on the glasses.

For a barcode test, position one EAN-13, EAN-8 or UPC-A product barcode in view and select **Scan barcode**. The HUD shows the first code confirmed in two consecutive analysis results, elapsed time from the first camera frame to that read, frame size and frames analyzed per second. Select **Stop scanning** between products to take a fresh measurement. The decoder runs locally. The Pixel 7 Pro virtual camera decoded a known EAN-13 in this mode. It displayed no code with the target out of sight, cleared the read on restart, and released the camera on stop and exit. The RV101 wearer confirmed a correct retail barcode read. Wearable barcode throughput remains to be measured.

Version 0.8.0 separates product boxes from identity lookup. Boxes and readable Latin-script text stay visible during a lookup and when the catalog returns no match. Barcode and catalog-confirmed identities retrieve prices and available Open Food Facts details. **Settings → Enable web search** lets a paired build send a stable package title to the configured search provider. An exact structured product result can supply a description, source link, and publisher rating. Camera images stay on the glasses. Hebrew and Arabic package text recognition, logo-only identification, and physical placement at typical shopping distances need further work.

At a 480 × 398 viewport on the Pixel 7 Pro emulator, a barcode from the virtual camera completed the three-point calibration. The rendered label moved right and up as the view changed, cleared when the barcode left view, and returned after relaunch using the saved calibration. **Scan barcode** also decoded the target after leaving **Follow label**.

The Pixel 7 Pro emulator verified the 480 × 398 layout, 640 × 480 frame delivery, and camera release on manual stop and when leaving the app. Build and lint checks passed. Hi Rokid reported RV101 firmware `1.29.013`. The wearer reported a first frame and **640 × 480 at 24.9 FPS** on the physical RV101. This is the frame callback rate measured by the calibration probe. The wearer confirmed all five marks are visible in both lenses and asked for a higher position. Optical error and motion latency for **Follow label** still need a physical RV101 check.

## Remaining acceptance and coverage

- Exercise paired live view with real products, name and barcode recognition range, label placement, two-product comparison, lens localization, voice availability, reconnect, and battery on the RV101.
- Logo- and shape-only identification and continued tracking of packages with no recognizable text or barcode require a visual product model and validation.
- Collect verified branch coordinates and qualify each of the six download-only publishers' automatic routes. Incremental price refresh and unattended import deployment are separate from the full-snapshot importer.
- Manufacturer product feeds, automated analysis of advertised discount claims, split-basket routing, and production migration to PostgreSQL remain follow-up work. Current history reports observed published prices and branch basket totals use current regular offers.

[Architecture](docs/ARCHITECTURE.md) · [Source and device research](docs/RESEARCH.md) · [Roadmap](docs/ROADMAP.md)
