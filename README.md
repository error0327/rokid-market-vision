# Market Vision AI

**Discontinued.** I stopped developing Market Vision after hitting a dead end with the Rokid RV101. The side-mounted camera made it hard to aim at a barcode or QR code and get a sharp image from a distance. The display covered too little of my view to reliably point to the right product on a shelf. I never verified a full two-product comparison with live prices in the aisle.

You're welcome to fork this repository and continue the project in your own fork. [Read the development story and see the concept images](https://hit-arena.blogspot.com/2026/12/why-i-stopped-building-market-vision.html).

## Where to pick up

The last prototype moved from pointing at shelves to holding up one product at a time. Start with [HeldPackages.java](glasses-probe/src/main/java/dev/marketvision/glassesprobe/HeldPackages.java) for how it associates a package with a hand and [ProductCards.java](glasses-probe/src/main/java/dev/marketvision/glassesprobe/ProductCards.java) for how it keeps two results on screen. A useful first test is to pick up two similar products in succession and check that each card keeps the right identity and branch price.

The [phone companion](app/) manages pairing and shopping history. The [phone link](phone-link/) connects it to the glasses. The [backend](backend/) uses Israeli grocery data. You'll need to run your own backend for live lookups. See the [architecture notes](docs/ARCHITECTURE.md) and [provider research](docs/RESEARCH.md) for details.

## The two apps

| App | Runs on | What it does |
| --- | --- | --- |
| Market Vision AI | Android phone | Review what the glasses showed, install or pair Rokid glasses, and set the shopping area and language. |
| Market Vision · Rokid | Rokid RV101 | Lift up to two products to see their prices, ratings and available facts in fixed cards. Compare the products or use local voice where supported. |

The phone supplies the shopping area and language during pairing. With QR pairing, the glasses join the phone's private hotspot and the phone relays requests to the configured HTTPS backend using its own internet connection. Grip detection and packaging recognition run on the glasses. Price requests carry the barcode. The phone keeps recent Activity entries available offline. Device acceptance for this integrated build is pending.

For a physical pilot, build both APKs against the same configured HTTPS endpoint:

```powershell
.\gradlew.bat -PmarketApiUrl=https://your-market-api.example :app:assembleDebug :glasses-probe:assembleDebug
```

### Install the glasses app from Market Vision

1. Connect the RV101 to Hi Rokid once. Leave Bluetooth and phone Wi-Fi on. Phone-led installation requires Android 12 or later.
2. In **Market Vision AI → Rokid setup**, select **Install or update on glasses**. Approve Rokid's device-management prompt when it appears. The phone sends its bundled Market Vision APK, checks that the package is installed, and opens the setup screen in the lenses.
3. In **Rokid setup**, tap **Show pairing QR**. In the lenses, select **Pair phone** and use the live camera view in the box to get the entire QR in view. Approve the Wi-Fi join prompt if it appears. The phone shows when its private hotspot is waiting and when the glasses have connected. Pairing can finish while the price server is unreachable.
4. Use **Settings → Apply current area and language** after changing either. When you finish shopping, tap **Stop hotspot** on the phone or use the notification. After stopping the hotspot, show and scan a new QR to reconnect. On previously paired glasses, select **Pause → Phone connection → Scan phone QR**.

Open Market Vision from the glasses launcher. After camera permission is granted, live view starts on launch. Hold the product with your grip and the front label or barcode in the camera view. One readable frame can open a card when the grip is clear. A small lift can help the app associate the package with your hand. After the card appears, turn or lower the product. The card stays for 20 seconds by default, and the camera keeps looking for another product. The two fixed slots fill independently. A third product takes the older slot. Use **Details** for sources and recognized text, or **Compare** once two product identities are verified. **Settings → Card time** changes the display duration for new cards. **Pause** opens the standalone barcode scan, camera diagnostics and phone connection.

This route uses [Rokid's CXR-L SDK](https://developerdoc.rokid.com/sdk?lang=en). Hi Rokid supplies the authorized device link. Market Vision owns the installation flow, so the user skips the Toolbox and file picker. CXR-M is the documented direct-connect option and requires Rokid business access. An in-place update from phone build 0.3.2 was confirmed on an RV101, and the relaunched glasses app requested a pairing code from the local HTTPS backend.

The debug phone build embeds the signed APK produced by the glasses module in the same build. For a release phone build, pass `-PmarketRokidReleaseApk=C:/path/to/signed-glasses.apk` with a signed glasses APK built against the same HTTPS endpoint. Use the original glasses signing key for updates. A release phone build without a bundled APK can pair with an app already installed on the glasses.

If the Rokid install service refuses a connection, close any other glasses installer connected to Hi Rokid and retry from Market Vision. Each attempt obtains the current grant from Rokid, and a transient service-bind failure gets one retry. Updates use the signed in-place install path and retain the settings stored on the glasses.

### Pair physical devices with the local backend

The Rokid install uses a temporary connection for APK transfer. QR pairing uses a separate hotspot created by Market Vision. With QR pairing, only the phone needs to be able to reach the market server. To use the manual pairing code instead, select **Use a code** in the lenses and **Use a pairing code** on the phone. Both devices need a route to the server for that flow. Substitute the development computer's private IPv4 address for `LAN_IP` in both commands.

```powershell
python -m pip install cryptography
python -m backend.lan_https LAN_IP
```

With the local server running, build the phone APK with the generated public CA to include the matching glasses APK.

```powershell
.\gradlew.bat :app:assembleDebug "-PmarketApiUrl=https://LAN_IP:8766" "-PmarketDebugCa=var/lan-https/LAN_IP/ca.pem"
```

The private keys stay in the ignored `var` directory. The debug apps trust the local CA only for the configured host. Release builds use system certificate authorities. Away from the development LAN, configure a hosted HTTPS endpoint the phone can reach over mobile data.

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
| `MARKET_BRAVE_SEARCH_KEY` | Optional server-side Brave Search API key. Enables source-linked product descriptions, published GTINs and structured publisher ratings when the wearer enables web search on the glasses. |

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

- Open **Activity** to review recognized products and open a result for the price, rating, facts and available sources shown in the lenses.
- Use **Rokid** to install or update the glasses app and choose QR or manual-code pairing. The setup screen uses an official [Rokid Glasses photo](https://global.rokid.com/products/rokid-glasses).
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

Live view uses the bundled MediaPipe hand model, object bounds and packaging evidence to select held products. The cards show a recent branch price when found. When it is missing, a short fact can take its place. **Settings → Enable web search** lets a paired build search by product name or barcode when the backend has a Brave Search API key. An exact structured product result can supply a description and a publisher rating with its count. A matching published GTIN can lead to a regular-price lookup in the official branch data. The publisher and URL appear in **Details**. Camera images stay on the glasses. Packaging OCR currently reads Latin script.

An earlier Pixel 7 Pro emulator build verified three-point barcode calibration in the 480 × 398 viewport. The fixed cards use the display’s own coordinates. The calibration guide remains available as a camera diagnostic.

The Pixel 7 Pro emulator verified the 480 × 398 layout, 640 × 480 frame delivery, and camera release on manual stop and when leaving the app. Build and lint checks passed. Hi Rokid reported RV101 firmware `1.29.013`. The wearer reported a first frame and **640 × 480 at 24.9 FPS** on the physical RV101. This is the frame callback rate measured by the calibration probe. The wearer confirmed all five marks are visible in both lenses and asked for a higher position. Held-product selection and fixed-card readability still need a physical RV101 check.

## Remaining acceptance and coverage

- Exercise paired live view with real products, name and barcode recognition range, label placement, two-product comparison, lens localization, voice availability, reconnect, and battery on the RV101.
- Logo- and shape-only identification and continued tracking of packages with no recognizable text or barcode require a visual product model and validation.
- Collect verified branch coordinates and qualify each of the six download-only publishers' automatic routes. Incremental price refresh and unattended import deployment are separate from the full-snapshot importer.
- Manufacturer product feeds, automated analysis of advertised discount claims, split-basket routing, and production migration to PostgreSQL remain follow-up work. Current history reports observed published prices and branch basket totals use current regular offers.

[Architecture](docs/ARCHITECTURE.md) · [Source and device research](docs/RESEARCH.md) · [Roadmap](docs/ROADMAP.md)
