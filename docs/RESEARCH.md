# Source and device research

Checked against vendor documentation and publisher endpoints on 28 November 2026.

## Rokid

The display-equipped **Rokid Glasses** have dual monochrome green 480 × 398 Micro-LED waveguides and a 23° field of view. **Rokid AI Glasses Style** has no in-lens display. Rokid's AIUI design guide specifies a 480 × 352 area. The simulator uses the optical panel ratio with inset fixed cards. Legibility, the supported viewport and the input mapping require hardware testing. [Display specifications](https://global.rokid.com/blogs/news/rokid-glasses-are-lightweight-ar-smart-glasses-with-micro-led-displays-and-a-499-price-tag) · [Style specifications](https://global.rokid.com/en-hispano/blogs/academy-style/5-1-tech-specs) · [AIUI guide](https://kr.rokid.com/43)

| Path | Vendor-documented capability and access |
| --- | --- |
| CXR-L | Companion through Hi Rokid. An authorized ready session can capture remote JPEGs or receive PCM audio. Custom View renders layouts from JSON. A Custom App session supports bidirectional commands. |
| CXR-M | Direct Android connection, real-time audio/video, display customization and CXR-S communication. Enterprise approval required. The vendor says it cannot be used concurrently with Hi Rokid on the same phone. |
| CXR-S and bare metal | Android on the glasses. CXR-S pairs with CXR-M. Bare metal gives direct access to parts such as camera, buttons and IMU. |
| AIUI | Browser-based agent development and simulation. Its design constraints apply to AIUI agents. |

[Official SDK portal](https://developerdoc.rokid.com/sdk?lang=en) · [CXR-L, CXR-M and CXR-S guide](https://kr.rokid.com/43)

The user-supplied packaging identifies the target as **Rokid Glasses RV101**. Rokid lists RV101 in the display-equipped Rokid Glasses family and documents native Android apps on YodaOS-Sprite (API 31). The personal-profile Hi Rokid app reported Founder Version and installed firmware `1.29.013` on 28 November 2026. The global Hi Rokid package reports app version `G1.17.1.1112`. The firmware region and native APK installation route still need confirmation. [RV101 product page](https://tw.rokid.com/zh-TW/products/rokid-glasses) · [Rokid model list](https://global.rokid.com/pages/security-center)

The first hardware test is the separate `glasses-probe` APK. It measures whether a native activity can draw marks and obtain continuous CameraX buffers on this firmware. The wearer reported a first frame and **640 × 480 at 24.9 FPS** on the physical RV101 with firmware `1.29.013`. This measurement covers frame delivery in the probe. The wearer confirmed all five marks were visible in both lenses and requested a higher HUD. Version 0.2.0 added a saved vertical adjustment. The wearer confirmed that version 0.3.0 read their barcode correctly with its bundled decoder. Version 0.4.0 adds a three-point optical calibration and follows the position of one visible barcode. The reported app viewport measures the Android layout. Wearable barcode-processing throughput, optical alignment and motion latency still need measurement on the RV101. The camera and eyes view the target from different positions, so alignment can vary with distance. [CameraX image analysis](https://developer.android.com/media/camera/camerax/analyze)

The native live view bundles the upstream float16 v1 MediaPipe Hand Landmarker task. The bundled asset has SHA-256 `fbc2a30080c3c557093b5ddfc334698132eb341044ccee322ccf8bcf3607cde1`. It runs locally with up to two hands. [MediaPipe model and Android examples](https://developers.google.com/edge/mediapipe/solutions/vision/hand_landmarker)

Phase 2 needs the firmware region and a verified installation route. Check the effective viewport, indicators and permissions for camera/audio, text glyphs and RTL, tap/swipe input, capture latency and reconnect. CXR-L remote JPEGs are a candidate for barcode work. Continuous capture requires qualifying CXR-M or a device-native path.

## Israeli market data

Section 30 of Israel's Food Sector Competition Promotion Law describes branch-level machine-readable publication for qualifying retailers and permits private and commercial use of the published data without payment. Third-party APIs have separate terms. [Law text](https://fs.knesset.gov.il/19/law/19_lsr_301575.pdf) · [Competition Authority retailer list](https://www.gov.il/he/pages/bigretailerslist2025up)

| Retailer | Publisher channel | Pilot status |
| --- | --- | --- |
| Shufersal | [Official price portal](https://prices.shufersal.co.il/) | Stores 1 and 2 imported |
| Carrefour | [Price portal](https://prices.carrefour.co.il/) · [Second portal](https://shilut.carrefour.co.il/) | Stores 2, 4, 89, 116 and 128 imported from the first portal |
| Rami Levy | [Retailer instructions and portal](https://www.rami-levy.co.il/he/price-transparency) | Identified the public session-based route |
| Victory | [Retailer price transparency link](https://victory.co.il/) | Identified publisher link |
| Yohananof | [Consumer Council directory](https://www.consumers.org.il/item/transparency_price) | Historical route identified |
| Osher Ad | [Consumer Council directory](https://www.consumers.org.il/item/transparency_price) | Historical route identified |
| Keshet Teamim | [Consumer Council directory](https://www.consumers.org.il/item/transparency_price) | Historical route identified |
| Tiv Taam | [Consumer Council directory](https://www.consumers.org.il/item/transparency_price) | Historical route identified |
| Super-Pharm | [Official price portal](https://prices.super-pharm.co.il/) | Stores, PriceFull and PromoFull adapter exercised for branch 98 |

The Shufersal, Carrefour and Super-Pharm adapters read official Stores and PriceFull files. The import also reads available PromoFull snapshots for Carrefour and Super-Pharm. The local file importer accepts official downloads for the remaining requested retailers. The city mapping uses a subset of official locality codes. Radius coverage depends on a separately verified branch-coordinate CSV. Incremental prices, automated access for the other six retailers, and namespace handling for Carrefour's two portals still need qualification. [CBS locality code reference](https://www.cbs.gov.il/he/publications/DocLib/2025/1952/e_print.pdf)

Cheapersal advertises 100 requests/day and 3,000/month on its free key tier, with custom pricing at higher volumes. The API documents barcode lookup, city and radius filters, branch prices, promotions and branch history. Its price example omits a per-offer source timestamp. The adapter labels freshness unknown when it receives no attributable timestamp. The service advertises 30+ chains. Coverage of all nine requested retailers, authenticated response behaviour, and applicable reuse and caching terms need validation under a real key. [Developer plans](https://cheapersal.co.il/developers) · [API reference](https://cheapersal.co.il/developers/docs)

## Product data

Open Food Facts has a barcode lookup API, asks users to identify their app via User-Agent, and applies per-endpoint limits. Its database is under ODbL. Keep attribution and review the applicable obligations before permanently combining or redistributing data. Read-only product records, including missing-field and not-found responses, were exercised. Manufacturer data, packaging OCR and other barcode databases remain possible future sources. [Open Food Facts API and reuse terms](https://openfoodfacts.github.io/openfoodfacts-server/api/) · [ML Kit](https://developers.google.com/ml-kit/vision/barcode-scanning/android) · [CameraX](https://developer.android.com/media/camera/camerax/analyze)
