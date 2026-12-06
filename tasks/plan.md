# Market Vision AI remaining development plan

## Current milestone — recognize once and keep scanning

1. Accept a usable name or barcode from a single readable sample when the grip and package association is strong. Keep motion corroboration for weaker associations and leave camera images on the glasses.
2. Give each recognized product a timed HUD card independent of the camera track. Default to 20 seconds, selectable in Settings. Keep two fixed slots and reuse the oldest slot when a third distinct product is recognized.
3. Continue scanning while the cards are visible and while market requests run. Use the official catalog to match read names, the verified GTIN for branch prices, and opt-in web search for product identity, description and publisher ratings. Apply late replies to the product that requested them.
4. Verify brief reads, dropped camera tracks, successive and simultaneous products, result ordering and expiry with automated tests. Check settings and the HUD in the Pixel 7 Pro emulator, and record any outstanding RV101 optics and in-hand tests separately.

The first shopping pilot ends when you can scan or compare two products in the aisle, see sourced prices in the lenses, and keep the phone in your pocket during the shopping session. On the physical RV101, test a brief front-label read while holding the product at the center of your view, lower it, and confirm that the first card stays visible while a second product is recognized. Repeat with two products held together.

## Earlier milestones

## Starting point

- The RV101 wearer confirmed the calibration marks, a 640 × 480 camera feed at about 24.9 raw callbacks per second, and one correct barcode read. That callback rate measures frame delivery. Barcode-analysis throughput and optical tracking latency still need measurement.
- The v0.4.0 native probe moves a single barcode label after three-point calibration. The Pixel 7 Pro emulator verified movement, label expiry, and calibration persistence. The next hardware test is optical alignment after calibration.
- The Android companion already has barcode and product lookup, English, Hebrew, Arabic and Russian resources, a green HUD simulation, branch-price comparison and a two-barcode camera preview.
- Official Shufersal and Carrefour data have been exercised for seven pilot branches. The backend uses manually refreshed full snapshots, city filtering and source freshness. Cheapersal has an optional adapter that needs authenticated validation.

## Target architecture

| Component | Responsibilities |
| --- | --- |
| Native RV101 app | Camera, live barcode identity and position, short-lived package tracks when qualified, calibration, green lens layout, touch controls and audio where firmware supports it. |
| Android companion | Setup, permissions, language, location and preferences, internet lookups, detailed comparison and shopping tools. Test session recovery with the screen locked and the phone in a pocket. |
| FastAPI backend | Verified branch prices, source timestamps, product facts, and later promotions, history and provider integrations. Keep provider credentials server-side. |

Use the existing native camera and display path for the first slice. Prove a supported, authenticated phone-to-glasses link on the exact firmware before choosing a transport for production. Test opt-in features separately. The prices path needs the barcode and minimal lookup context, such as city. Keep live images on the glasses or phone; any later cloud vision feature needs explicit opt-in and a narrowly cropped image. Decouple price lookups from frame updates so network timing cannot move a label.

## Delivery order

| Milestone | What ships | Evidence required |
| --- | --- | --- |
| 1. Wearable alignment | A repeatable calibration and a label that follows one visible barcode in the actual lenses. | Wearer checks each lens while moving the product and head at near, usual and farther distances. Record analyzed updates per second, alignment drift, motion-to-display delay and loss behavior. Use the results to decide whether one calibration distance is sufficient. |
| 2. One live price | A glanceable green card with product name, ILS price and branch. Source and publication time are available on the details view. The phone looks up the price through the HTTPS backend. | Scan a known barcode on RV101, see the matching price move with the product, open its source details, then exercise missing prices, expired data, loss of network and reconnection with the phone locked. |
| 3. Two products and hands-free shopping | Two independently tracked labels, an in-lens price and unit-price comparison, and touch and voice controls. The app starts with the barcode visible and can later hold the track briefly after the package turns, if reliable. | Test two products crossing and leaving view. A label clears as soon as identity is uncertain. Validate shopping commands, spoken responses, controls and four-language layouts on the wearable. |
| 4. Israeli market coverage and nearby shopping | Automated official feeds with branch-specific prices and promotions, wider retailer coverage, city or radius filtering, and branch navigation. | Compare prices and promotions against publisher files. An offer is traceable to provider, branch, barcode and publication time or an explicit unknown state. Nearby ranking is scoped to covered branches and current offers. |
| 5. Product analysis and recommendations | Packaging OCR and translation, verified manufacturer facts, ingredient preferences, declared allergens, nutrition comparison and grounded recommendations or alternatives. Configurable AI vision helps when the barcode cannot be read. | Use real packages in the four supported languages, including unreadable and conflicting data cases. Every fact has provenance and an unknown state. Recommendations cite the facts or prices behind them. |
| 6. Advanced shopping and release | Shopping lists and baskets, basket totals and optimization, price history and discount analysis, price-drop notifications, offline facts and shelf-analysis experiments. | Verify totals and historical prices against recorded rows, run a real aisle session, exercise battery, heat, reconnect and permissions, then verify signing, install, update and the documented rollback path. |

### Key decisions to prove

- **Optical tracking.** The current display mapping is two-dimensional and calibrated at a chosen distance. Measure offset in each lens before investing in more sophisticated tracking. Test depth-dependent correction only if drift justifies it. A compact fixed card is the fallback when a reliable product position is unavailable.
- **Identity tracking.** Extend from one visible barcode to two, then test package tracking behind the same identity. Require barcode re-acquisition or another dependable match when product identity becomes uncertain.
- **Market scope.** Start the wearable pilot with Shufersal and Carrefour. Qualify Rami Levy, Victory, Yohananof, Osher Ad, Keshet Teamim, Tiv Taam and Super-Pharm individually. Validate Cheapersal coverage, rates, cost, reuse and cache terms under an authorized key before making it a production dependency. [Cheapersal API documentation](https://cheapersal.co.il/developers/docs)
- **Transport and distribution.** Validate the firmware and install route for signed builds and updates. Select the phone link after exercising setup, lost-link recovery, and session continuity. Evaluate CXR options if the native route needs them. [Rokid SDK portal](https://developerdoc.rokid.com/sdk?lang=en)
- **Price freshness.** Carry published price, publication time and item-change time as distinct fields where available. Keep promotion eligibility and required quantity distinct from the regular price. Show data as stale or unknown when the source requires it.

## Verification

Build and lint affected Android modules with JDK 17. Run the focused wearable and mobile unit tests and `python -m unittest backend.test_market` when backend behavior changes. Use Pixel_7_Pro for repeatable checks and record RV101 checks separately. Physical phone deployment requires the user's request and verification of the selected device and personal profile.

The [implementation checklist](todo.md) holds the small tasks and their pass conditions. The [project roadmap](../docs/ROADMAP.md) retains the original phase structure.
