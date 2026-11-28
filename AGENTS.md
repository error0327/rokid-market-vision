# Market Vision AI

- Read the README, architecture notes and relevant provider research before changing data or hardware integration.
- Build with JDK 17 and the Gradle wrapper. Keep Phase 1 runnable on Pixel_7_Pro. Run `python -m unittest backend.test_market` and `.\gradlew.bat :app:assembleDebug :app:lintDebug` when changing their respective code.
- Use a physical phone only on explicit request. Select its exact ADB serial and inspect user IDs and profile types. Verify the personal profile and check whether a managed profile has the package before replacing shared code. Use explicit numeric user targeting and verify installation and launch. Stop before any update that would affect a work-profile copy. Record Rokid hardware checks separately from simulator checks.
- Trace prices to a branch, barcode, provider and publication time. Leave unavailable facts and unpublished timestamps unknown. Keep regular prices separate from promotional conditions.
- Keep credentials server-side and out of Git. Process camera images locally unless a future feature obtains opt-in to upload.
- Preserve English, Hebrew, Arabic and Russian resources and RTL support. Exclude snapshots, logs and build outputs from Git.
