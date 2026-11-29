# Market Vision AI implementation checklist

Numbers reflect dependencies. An unchecked item still needs implementation, verification, or both. See the [remaining development plan](plan.md) for the architecture and pilot scope.

## 1. Verify product following on the glasses

- [ ] **1.1 Run the initial RV101 alignment test.** Install the v0.4.0 probe, calibrate once, move one product left, right and up, turn your head, then hide the barcode. Record visible offset, lag, loss response and any hardware input issue. Depends on access to the physical glasses.
- [ ] **1.2 Measure the useful tracking range.** Check each eye and near, usual and farther shopping distances. Record camera callback rate, analyzed updates per second and motion-to-display delay separately. Use the results to define pilot tracking limits and a repeatable validation scene. Depends on 1.1.
- [ ] **1.3 Address observed alignment or control issues.** Improve calibration, drift handling, label placement or display position as the recorded issues warrant. The wearer can recalibrate, and unreliable positions clear or fall back to a fixed card. Depends on 1.2.
- [ ] **Checkpoint.** One visible barcode follows product and head movement on the actual RV101 within the agreed working distance. Record emulator and hardware results separately.

## 2. Show a real price on the glasses

- [ ] **2.1 Prove phone-to-glasses messages.** Send a barcode from the native app and return a test response through an authenticated session on the target firmware. Exercise pairing, disconnect, reconnect and use with the phone locked. Resolve the supported transport before integrating prices. Can start while 1.2 is being measured.
- [ ] **2.2 Prepare the pilot lookup service.** Serve imported Shufersal and Carrefour prices over HTTPS, refresh the pilot branch data and expose explicit missing, stale and unavailable states. Verify a known product against its publisher file. Independent of the wearable link.
- [ ] **2.3 Render one live price card.** Show product name, real ILS price and branch. Open the provider, publication time, supported unit price and nearby comparison on demand. Verify that late responses cannot attach to a different product. Depends on 1.3, 2.1 and 2.2.
- [ ] **Checkpoint.** A physical RV101 scan produces the correct sourced price while the phone is in a pocket. Repeat with a missing offer, stale data, and a disconnected phone.

## 3. Compare products and shop hands-free

- [ ] **3.1 Track two visible barcodes.** Keep two lens labels legible and correctly attached through objects crossing, overlapping, leaving the frame or sharing a barcode. Clear an ambiguous anchor and test that labels never swap. Depends on 2.3.
- [ ] **3.2 Compare products in the lenses.** Add glanceable price, savings and unit-price views, with heavier details on the phone. Verify per 100 g, kg and liter conversions only when source quantities support them. Depends on 3.1.
- [ ] **3.3 Track packaging through a short barcode occlusion.** Seed a local tracker from a confirmed barcode. Test turning, similar packages, crossed tracks, temporary occlusion and re-acquisition. Expire the track on uncertainty. Depends on 3.1.
- [ ] **3.4 Add touch and voice controls.** Test glasses microphone and audio route support, then implement controlled commands such as compare, cheapest, and repeat. Verify permission, background and noisy-aisle behavior. Depends on 2.1 and 3.2.
- [ ] **3.5 Localize the production glasses screens.** Verify English, Hebrew, Arabic and Russian, including RTL, glyphs, mixed barcode or currency text, and spoken output where supported. Depends on 3.2 and 3.4.
- [ ] **Checkpoint.** Compare two products, open details and recover from loss of the track or link during a wearable shopping session.

## 4. Expand Israeli price coverage

- [ ] **4.1 Automate feeds for the existing chains.** Schedule regular full snapshots and incremental updates, reconcile branch identities and Carrefour namespaces, and record freshness and ingestion errors. Test retries and out-of-order updates. Can start after 2.2.
- [ ] **4.2 Certify the remaining retailer adapters.** Qualify Rami Levy, Victory, Yohananof, Osher Ad, Keshet Teamim, Tiv Taam and Super-Pharm one at a time. For each, validate current publisher access and reconcile sample branch and barcode prices against the source. Depends on the importer contracts from 4.1.
- [ ] **4.3 Evaluate Cheapersal with an authorized key.** Check coverage of the requested retailers, timestamps, branch IDs, promotions, limits, cost and reuse terms. Confirm its fallback behavior and decide whether to enable it. Can run independently once a key is available.
- [ ] **4.4 Show branch promotions.** Import and render dates, quantity, membership and other verified conditions. Test expiry and eligibility, and keep those offers separate from regular price ranking. Depends on 4.1.
- [ ] **4.5 Find the cheapest nearby branch.** Validate branch coordinates, add opt-in radius search with city selection available, and open route directions from the companion. Use current published offers from covered branches and test distance and price ordering. Depends on 4.1.
- [ ] **Checkpoint.** Published values reconcile with their sources. The app can distinguish current, stale, missing and conditional prices and clearly state the coverage of nearby rankings.

## 5. Analyze products and personalize results

- [ ] **5.1 Add sourced product facts.** Expand the existing Open Food Facts integration with verified manufacturer data and qualified barcode sources. Record per-field source and language, and test discrepancies and unavailable fields.
- [ ] **5.2 Read and translate packaging.** Qualify local OCR and translation per language, label uncertain text, and preserve relevant originals for review. Test glare, curved labels and small print. Depends on 5.1.
- [ ] **5.3 Add visual identification when a barcode is unreadable.** Benchmark a configurable vision provider such as GPT or Gemini with local processing first. Require explicit opt-in for cropped cloud images. Use confidence and confirmation for similar packs. Depends on 5.1 and can reuse 3.3.
- [ ] **5.4 Compare declared ingredients, allergens and nutrition.** Add user ingredient preferences. Display declaration, trace language and unknown states clearly, and compare matched units. Test conflicting sources and missing data. Depends on 5.1 and 5.2.
- [ ] **5.5 Recommend products and alternatives.** Explain each suggestion with verified facts, preferences or prices. Test scenarios with missing facts and show the evidence available for the suggested alternative. Depends on 5.4 and the price comparison from 3.2.
- [ ] **Checkpoint.** A shopper can inspect, compare and understand the sources and uncertainty for a recommendation across the supported languages.

## 6. Add advanced shopping tools and prepare release

- [ ] **6.1 Save shopping lists and build baskets.** Add quantities and show branch totals and potential savings on the phone, with a compact lens summary. Mark missing items and conditional promos explicitly. Depends on 3.2 and 4.4.
- [ ] **6.2 Optimize the basket.** Rank complete and partial baskets across branches, account for travel or split shopping if selected, and verify totals against published offers. Depends on 4.5 and 6.1.
- [ ] **6.3 Store historical prices.** Add dated price and promotion records using PostgreSQL when production ingestion and history require it. Test reliable replay, backups and accuracy of history charts. Depends on 4.1 and 4.4.
- [ ] **6.4 Analyze discounts and send price-drop notifications.** Compare like-for-like branch, product, unit and terms over time. Require sufficient history for discount flags. Deduplicate alerts and test notification preferences. Depends on 6.3.
- [ ] **6.5 Cache product facts offline.** Use Room for local product facts and session preferences. Show source and age for cached information and clearly mark unavailable refreshed prices. Test without a network. Depends on 5.1.
- [ ] **6.6 Qualify automatic shelf analysis.** Test multiple labels and packages from the live view. Require reliable barcode or package identity before attaching a product price and bound the number of visible cards. Depends on 3.3 and 5.3.
- [ ] **6.7 Validate device and service readiness.** Measure battery, temperature, real-time updates, reconnect and permissions in a real shopping session. Verify HTTPS, credentials, release signing, install and rollback for both apps. Configure the GitHub destination once known. Depends on the features included in the release.
- [ ] **Checkpoint.** The release candidate completes a physical shopping session, with tested recovery and a documented install/update path.
