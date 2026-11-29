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

The native RV101 app starts its live view when the app opens with camera permission. It maps up to two distinct identified products from rotation-adjusted camera coordinates to the viewport. The latest barcode or package name position moves each card with light smoothing. Cards expire after brief missed reads, with a longer interval for the sampled text recognition path. Optional three-point alignment fits a 2D affine transform at the wearer's chosen distance, saved with the frame size, rotation and viewport dimensions. Physical tests still need to measure recognition range, parallax and placement error. [CameraX image analysis](https://developer.android.com/media/camera/camerax/analyze)

The glasses analyze camera images locally. Periodic Latin-script OCR supplies bounded candidate names to an authenticated catalog endpoint. It resolves only a full normalized retailer name that identifies a unique verified GTIN. The returned barcode feeds the existing provenance-aware market lookup and comparison. Location of each card remains local. [ML Kit text recognition](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)

Each camera sample can supply generic object bounds and text lines. The glasses group nearby lines into up to two independently displayed items. Text regions provide a fallback while the downloadable object detector is unavailable. The glasses render provisional boxes before catalog results and maintain each item's bounds through short read gaps. A catalog miss keeps the observed text visible, with prices reserved for verified GTINs. [ML Kit object detection](https://developers.google.com/ml-kit/vision/object-detection/android)

With the wearer's web-search opt-in and a server key, a package title observed on consecutive samples can request external research. Requests contain only text. The server accepts an exact normalized name from structured `Product` data and returns its source URL, description, and any valid publisher aggregate rating. Regular price lookup still uses branch source records. [Brave Web Search API](https://api-dashboard.search.brave.com/app/documentation/web-search)

The comparison button keeps the last detected pair available for five seconds through brief recognition gaps. The cards expire independently, and a newly detected different product clears or replaces the comparison pair.

The phone claims a short-lived code displayed in the lenses. The backend stores hashes of separate phone and glasses session credentials. The phone credential controls area, language and revocation. The glasses credential authorizes wearable lookups. Both apps connect to the same backend. The RV101 needs Wi‑Fi or an internet-connected hotspot for prices. No phone background gateway or camera upload is required. The wearable moves labels from local detections, queries at most two label lookups concurrently and caches results briefly. It falls back to the barcode when unpaired and labels missing, unavailable or nonrecent prices explicitly. Push-to-talk uses the Android on-device recognizer and a local speech voice when available.

Phone-led installation uses a separate Rokid CXR-L `CUSTOMAPP` session scoped to the Market Vision glasses package. The phone requests device-management authorization and uploads only the signed APK embedded in its build. Rokid returns install, package presence and launch callbacks. The setup entry point opens the existing lens pairing flow. Installation and launch credentials stay on the phone and are distinct from backend price credentials. [Rokid SDK overview](https://developerdoc.rokid.com/sdk?lang=en)

Rokid's temporary hotspot carries the APK during installation. The launched app requests a pairing code from the same HTTPS backend as the phone over its own network connection. For private LAN development, both debug APKs can trust the development CA for the configured backend host. Release builds use Android's system trust store.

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
| `POST /v1/wearable/research` | Optional source-linked product description and published aggregate rating for an exact product name |
| `GET /v1/wearable/lookup/{barcode}` | Session-scoped price and optional product facts for the glasses |
| `POST /v1/packaging/analyze` | Optional authenticated, consented OCR assistance and translation |

SQLite stores branch identity and regular price rows keyed by normalized 14-digit GTIN. A full branch refresh is atomic and a newer snapshot cannot be replaced by an older one. Each confirmed price change is recorded by branch, barcode and publication time. The importer checks the XML chain and branch identity against the filename. Full promotion files are stored separately and attach current published terms to offers without entering the regular price ranking or basket totals.

Snapshots up to 36 hours old are labelled recent. This is a UI threshold. Item price change time is reported separately. Stale and unknown offers stay visible with a status label. Savings uses only recent regular offers for the exact barcode and area. Cheapersal returns the regular offer and can show published promotion terms separately. The API distinguishes unmatched barcodes and unavailable upstreams.

Normalized prices use source-declared measurements. The importer cross-checks a package amount against the declared unit price when both are available. Missing or ambiguous measures stay blank. Missing ingredients, nutrition, allergens and timestamps remain unknown. Product records stay separate from market data.

PostgreSQL can replace the SQLite store for production-scale ingestion and history. The phone keeps the basket, ingredient preferences and price watches locally. An opt-in periodic job checks for new lows within each saved area and uses recently published regular offers. Android battery and network policy control when the job runs.
