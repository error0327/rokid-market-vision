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
```

## Android

CameraX limits analysis to the camera view and passes frames to a bundled ML Kit barcode model. Accepted retail formats are EAN-8, EAN-13, UPC-A and ITF-14. Scan and manual input undergo checksum validation. A comparison can hold four products in memory. A city change clears the comparison so price data collected for different localities stays separate. The simulator uses a fixed aspect ratio and the phone details can scroll independently.

The app has no location or microphone permission. It sends GTIN, selected city and product lookup language to the backend. It releases captured frames after local processing and does not upload photos. Debug HTTP is scoped to the emulator host alias. A hosted API needs HTTPS, access controls, request quotas and suitable provider contact configuration before enabling a paid key.

## API and storage

| Endpoint | Result |
| --- | --- |
| `GET /health` | Imported branch count and configured price provider |
| `GET /v1/cities` | Localities in the official branch cache |
| `GET /v1/products/{barcode}?lang=he` | Open Food Facts record with source and edit time |
| `GET /v1/prices/{barcode}?city=תל+אביב` | Published regular prices in ILS, sorted by recency then price |

SQLite stores branch identity and regular price rows keyed by normalized 14-digit GTIN. A full branch refresh is atomic and a newer snapshot cannot be replaced by an older one. The importer checks the XML branch identity against the filename. It uses a bounded XML download and disallows entity expansion.

Snapshots up to 36 hours old are labelled recent. This is a UI threshold. Item price change time is reported separately. Stale and unknown offers stay visible with a status label. Savings uses only recent regular offers for the exact barcode and area. Cheapersal returns the regular offer and can show published promotion terms separately. The API distinguishes unmatched barcodes and unavailable upstreams.

Normalized prices use source-declared measurements. The importer cross-checks a package amount against the declared unit price when both are available. Missing or ambiguous measures stay blank. Missing ingredients, nutrition, allergens and timestamps remain unknown. Product records stay separate from market data.

PostgreSQL can replace the SQLite snapshot store for historical queries and concurrent ingestion. Room is reserved for offline Android facts and user preferences. Use adapters to keep Rokid, vision and speech SDKs separate from barcode, price and product contracts.
