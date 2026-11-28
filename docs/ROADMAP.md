# Development roadmap

| Phase | Deliverables and acceptance |
| --- | --- |
| 1 · Foundation | Android companion, barcode camera and photo scan, manual lookup, localized HUD simulator, sourced product facts, area-filtered branch prices and savings. Verify with the Pixel 7 Pro and live provider data. Validate optional Cheapersal with an authorized key. |
| 2 · Live product HUD and Rokid | Track visible barcodes in the camera HUD, keep up to two sourced prices beside their products, and remove stale anchors. Then qualify continuous frames and display placement on the exact Rokid model. Verify in-lens alignment, latency, voice controls and reconnect on hardware. |
| 3 · Product analysis | Add local OCR, packaging translation and verified manufacturer feeds. Compare ingredients and nutrition. Benchmark configurable GPT or Gemini vision on ambiguous packages. Use opt-in and on-device cropping for cloud image use. Add sourced, personalized recommendations and product alternatives. |
| 4 · Market intelligence | Add the remaining publishers, incremental files, promotion rules and dated PostgreSQL history. Add basket totals and optimization, shopping lists, radius ranking and navigation, discount analysis, price drop notifications, Room offline facts and shelf analysis. |

Keep price claims tied to the source, branch, barcode and date. Basket totals should identify missing products and conditional offers. OCR and visual recognition results should keep source evidence and confidence for review.


## Product-following HUD

1. **Phone camera prototype.** Match live barcode bounds to the camera preview. Keep price lookups independent of frame updates. Exercise two distinct barcodes, panning, partial visibility, and loss of the barcode. Short gaps may be smoothed. Remove a label when its identity or position can no longer be established.
2. **Hardware qualification.** The packaging identifies Rokid Glasses RV101. Hi Rokid reported firmware `1.29.013`. The wearer reported frame delivery at 640 × 480 and 24.9 FPS and saw all five marks in both lenses. Verify the saved display-position adjustment on the glasses, then run the probe’s **Scan barcode** test on retail products and record time to first read and frames analyzed per second. Evaluate authorized CXR-M if the native camera or display route fails. Keep the user’s saved vertical position separate from camera-to-display calibration. Verify camera-to-display geometry, field of view, per-eye alignment and distance-dependent parallax with a printed target. Measure motion-to-display delay, label position error and update rate while moving the head or product. A still-JPEG Custom View remains a discrete scan option.
3. **Track the package.** Use barcode identity to seed a local package detector or tracker. Retain identity through short occlusions only when the package track is stable. Verify that crossing products do not swap labels. Evaluate the detector on-device before choosing where to run it.
4. **Wearable shopping session.** Keep the phone companion available for market lookups while shopping. Add lens controls, then test power, permissions, connectivity, and recovery. Qualify any native glasses app against the model before selecting the packaging and deployment route.
