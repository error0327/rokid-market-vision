# Architecture

```mermaid
flowchart LR
    Camera["Camera or selected photo"] --> ML["On-device ML Kit"]
    ML --> Android["Compose app and view model"]
    Manual["Manual barcode"] --> Android
    Android --> API["FastAPI"]
    API --> OFF["Open Food Facts"]
    API --> SQLite["SQLite snapshots"]
    API --> Cheapersal["Optional Cheapersal"]
    Retailers["Official Stores and PriceFull files"] --> Importer["Import command"]
    Importer --> SQLite
    Android --> HUD["Monochrome HUD simulator"]
    Android --> Pair["One-time pairing and shopping context"]
    Pair --> API
    Glasses["Native RV101 app"] --> API
    Glasses --> Lens["Local tracking and lenses"]
```

## Android

CameraX limits analysis to the camera view and passes frames to a bundled ML Kit barcode model. Accepted retail formats are EAN-8, EAN-13, UPC-A and ITF-14. Scan and manual input undergo checksum validation. A comparison can hold four products in memory. A city change clears the comparison so price data collected for different localities stays separate. The simulator uses a fixed aspect ratio and the phone details can scroll independently.

The phone sends GTIN, selected city and product lookup language to the backend. It requests approximate location only for an explicit nearby search, and rounds coordinates before sending them in the request body. The app keeps offline product facts in a bounded SQLite cache, with a saved date shown on fallback. Barcodes and local packaging text recognition release their images on the device. Optional cloud packaging analysis requires HTTPS, a private access credential and consent for that photo. The backend passes the resized JPEG to the configured vision provider and returns a separately labelled reading. The reading cannot supply verified prices or overwrite sourced product facts.

## Live product HUD

The phone prototype uses CameraX's `MlKitAnalyzer` with view-referenced coordinates. Positions are normalized to the visible preview after rotation and crop. A short-lived track is keyed by normalized GTIN and follows the decoded barcode. Two distinct products can appear at once. The HUD keeps text inside its 480 × 398 aspect ratio and connects displaced labels to their barcode bounds. Nearby duplicate barcodes with the same GTIN share a label.

Market lookups run separately from camera analysis. A live session keeps at most two requests in flight and a 32-entry cache with short expiry. Labels show a regular price only when the backend reports a recent publication. Tapping a label opens the full product and price details. The app uploads neither camera frames nor bounding boxes.

The native RV101 app starts live view with camera permission. Its bundled MediaPipe model estimates up to two grips on the rotation-adjusted camera frame. Package bounds, OCR clusters and barcode positions provide candidate evidence. A single readable name or barcode can open a card when the fingers visibly grip the same package. Weaker associations use package and hand motion across samples. Two tracked background objects can compensate for a head pan. The camera image remains local. [MediaPipe Hand Landmarker](https://developers.google.com/edge/mediapipe/solutions/vision/hand_landmarker) · [CameraX image analysis](https://developer.android.com/media/camera/camerax/analyze)

Two fixed display slots retain recognized products independently of the camera tracks. Each card starts its own timer when it appears and can receive lookup results even after the package leaves view. New cards use the saved duration, 20 seconds by default. A third distinct product replaces the oldest card. Camera analysis continues while lookups and cards are active. The card can show a recent branch price, a publisher rating and a short fact. Real-world recognition, performance and readability still need RV101 testing.

Periodic Latin-script OCR supplies candidate names from held packages to the authenticated catalog endpoint. A match requires a full normalized retailer name that identifies a unique verified GTIN. The glasses can still show observed package text or sourced facts after a catalog miss. [ML Kit text recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2/android) · [ML Kit object detection](https://developers.google.com/ml-kit/vision/object-detection/android)

With the wearer's web-search opt-in and a server key, a readable product title or a known barcode can request external research. Requests contain product text and a barcode when available. Structured `Product` data with an exact normalized name or matching published GTIN can supply a description, aggregate rating and source URL. When the official name lookup finds no match and the web result identifies an unambiguous GTIN, the glasses can use it to request published prices by branch. [Brave Web Search API](https://api-dashboard.search.brave.com/api-reference/web/search/get)

The comparison button uses the verified identities on the two displayed cards. Price and product lookups run separately from web search so a slow publisher request leaves the official price path available.

The Activity feed records the card after the glasses render it. Later lookups update the same entry instead of creating another row. The glasses queue recent undelivered entries locally. The phone hotspot saves them locally over its authenticated relay, and manual-code pairing exchanges them through the paired wearable API. The phone keeps the most recent 100 results for offline review. The history carries displayed text, source metadata, and optional catalog image URLs. Camera frames stay on the glasses.

The backend stores hashes of separate phone and glasses session credentials. The phone credential controls area, language and revocation. The glasses credential authorizes wearable lookups. **Show pairing QR** starts an Android local-only hotspot in a phone foreground service. The QR carries the hotspot credentials, an expiring one-use pairing code and the relay's TLS certificate fingerprint. The glasses camera decodes it locally and asks Android to join that specific hotspot. The phone and glasses complete pairing over pinned TLS even when the price server is unavailable. The phone opens the backend session on the first price or product request and forwards only the supported wearable routes over its own internet connection. The manual code flow lets both apps access the backend directly. The wearable queries at most two price lookups concurrently and caches results briefly. It falls back to the barcode when unpaired and labels missing, unavailable or nonrecent prices explicitly. Push-to-talk uses the Android on-device recognizer and a local speech voice when available.

Phone-led installation uses a separate Rokid CXR-L `CUSTOMAPP` session scoped to the Market Vision glasses package. The phone requests device-management authorization and uploads only the signed APK embedded in its build. Rokid returns install, package presence and launch callbacks. The setup entry point opens the existing lens pairing flow. Installation and launch credentials stay on the phone and are distinct from backend price credentials. [Rokid SDK overview](https://developerdoc.rokid.com/sdk?lang=en)

Rokid's temporary hotspot carries the APK during installation. The launched app opens the QR camera when it still needs pairing. For private LAN development, both debug APKs can trust the development CA for the configured backend host. Release builds use Android's system trust store for upstream HTTPS.

## API and storage

| Endpoint | Result |
| --- | --- |
| `GET /health` | Imported branch count and configured price provider |
| `GET /v1/cities` | Localities in the official branch cache |
| `GET /v1/products/{barcode}?lang=he` | Open Food Facts record with source and edit time |
| `GET /v1/prices/{barcode}?city=תל+אביב` | Published regular prices in ILS, sorted by recency then price |
| `POST /v1/prices/nearby` | Official prices within a radius of verified branch coordinates |
| `GET /v1/history/{barcode}` | Dated observations of official regular prices |
| `POST /v1/basket/quote` | Fresh regular-price branch totals, with missing items identified |
| `POST /v1/wearable/pairings`, `POST /v1/wearable/claim` | One-time companion pairing |
| `POST /v1/wearable/identify` | Unambiguous match of a recognized package name to a verified GTIN in official retailer files |
| `POST /v1/wearable/research` | Optional source-linked product description, published GTIN and aggregate rating matched by name or barcode |
| `GET /v1/wearable/lookup/{barcode}` | Session-scoped price and optional product facts for the glasses |
| `POST /v1/wearable/activity`, `GET /v1/wearable/activity` | Glasses upload rendered card revisions and the paired phone reads them |
| `POST /v1/packaging/analyze` | Optional authenticated, consented OCR assistance and translation |

SQLite stores branch identity and regular price rows keyed by normalized 14-digit GTIN. A full branch refresh is atomic and a newer snapshot cannot be replaced by an older one. Each confirmed price change is recorded by branch, barcode and publication time. The importer checks the XML chain and branch identity against the filename. Full promotion files are stored separately and attach current published terms to offers without entering the regular price ranking or basket totals.

Snapshots up to 36 hours old are labelled recent. This is a UI threshold. Item price change time is reported separately. Stale and unknown offers stay visible with a status label. Savings uses only recent regular offers for the exact barcode and area. Cheapersal returns the regular offer and can show published promotion terms separately. The API distinguishes unmatched barcodes and unavailable upstreams.

Normalized prices use source-declared measurements. The importer cross-checks a package amount against the declared unit price when both are available. Missing or ambiguous measures stay blank. Missing ingredients, nutrition, allergens and timestamps remain unknown. Product records stay separate from market data.

PostgreSQL can replace the SQLite store for production-scale ingestion and history. The phone keeps the basket, ingredient preferences and price watches locally. An opt-in periodic job checks for new lows within each saved area and uses recently published regular offers. Android battery and network policy control when the job runs.
