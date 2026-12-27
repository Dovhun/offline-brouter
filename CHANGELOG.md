# Changelog

All notable changes to **Offline BRouter (Android)** are documented in this file.

## [1.0.1] - 2026-12-27

### Added
- **Refreshed Launcher Icon:** Added adaptive icon (`mipmap-anydpi-v26/ic_launcher.xml` & `ic_launcher_round.xml`) with `108dp` foreground scaled to `59.5%` and edge-clamped dark-olive bleed so the destination pin, compass rose, winding route, start ring, and offline Wi-Fi symbol all stay comfortably inside circular masks, plus full-bleed legacy & circle-masked round PNGs (`mdpi`–`xxxhdpi`) and an Android 13+ monochrome themed vector (`ic_launcher_monochrome.xml`).
- **In-Place `.rd5` Missing-Tile Download & Auto-Reroute:** Automatically detects missing `.rd5` segments along the active route bounding box (capped at 4 tiles), displays matching Ukrainian/English oblast names, downloads segments directly via the existing `ForegroundService` + HTTP `Range` pipeline with live progress/cancel/offline states, and reroutes locally on completion (with `Full region` / `Advanced` shortcuts for oblasts and areas outside Ukraine).
- **Bilingual `System / Українська / English` UI & Compact Top Navbar:**
  - Full native Android localization (`values/strings.xml` + `values-uk/strings.xml`, `171/171` key and format parity), `android:localeConfig`, and localized foreground download notifications/progress.
  - WebView custom overlay localization (`i18n.js`) covering GPS HUD, missing-tile banner, export defaults, top-navbar `Export` / `Import` (`Експорт` / `Імпорт`), and the 3 static `Import` dropdown items.
  - Modal localization (`i18n-modals.js`) covering **`Load Track as Route`** (including collapsible **`Tuning`** / **`Fuzziness`**) and **`No-go areas`** modals (including Bootstrap `data-browse` `Огляд` / `Browse` and validation messages). Remaining upstream `brouter-web` controls stay in English because upstream ships no `uk` locale pack.
  - Moved the compact **`УК` / `EN`** switcher pill onto the top navbar right after `Import` alongside a narrowed flex profile dropdown, preserving map viewport, profile, and route state across locale-triggered Activity recreation (`WebViewSupport.kt`).

### Changed & Fixed
- **Removed Slow Online Fallback & Fixed Stale Failed-Route Stats:** Removed the `brouter.de` online routing proxy in favor of 1-tap in-place `.rd5` downloads; routing failures now clear stale `time`/`elevation`/`energy` figures and display straight-line distance only (`Route not calculated · straight line XX.X km` / `Маршрут не побудовано · пряма XX,X км`), restoring stats cleanly once routing succeeds.
- **Base-Layer & Overlay Persistence Across Reload / Language Switch:** Fixed `Esri Hybrid (Satellite + OSM)` and custom `L.maplibreGL` overlays resetting to `Offline Vector (PMTiles)` on reload by assigning stable underscore IDs (`offline_vector`, `esri_hybrid`, `offline_contours`) and adding `layer-persistence.js` (`localStorage['offline/activeBaseLayer']` + empty-hash guard).
- **Android Back-Gesture Modal Dismissal & Floating Button Clearance:** Intercepted Android Back gestures via a dynamic `OnBackPressedCallback` (`WebViewSupport.kt` + `window.closeActiveWebModal()` with anti-trap fallback) so swiping Back closes open WebView Bootstrap modals instead of exiting the app (removing the old `canGoBack()` / `goBack()` handler), and hid the native `dataManagerFab` (`setWebModalOpen`) plus `#nav-gps-btn` / `#nav-hud-pill` while any modal is open.
- **Garmin BLE Header Spacing:** Added clean horizontal spacing and shortened header copy in `dialog_ble_upload.xml` so the header never collides with the `Шукати поруч` / `Scan Nearby` button.
- **CI Headless JS Test Suite:** Added `route-fallback.test.js`, `layer-persistence.test.js`, and `i18n-modals.test.js` to GitHub Actions CI (`~5.9 MB` / `5.90 MB` signed release APK).

## [1.0.0] - 2026-12-27

Initial public release.

### Added
- **Embedded Offline BRouter Engine (`v1.7.11`)** served over loopback-only HTTP (`127.0.0.1:17777`) with `brouter-web` UI, 8 bundled authentic `.brf` profiles, and custom `.brf` profile import via SAF.
- **Region-First Offline Data Manager (3 tabs: `Regions`, `Profiles`, `Advanced`):**
  - Catalog of all **24 Ukrainian Oblasts + AR Crimea** plus **`Карпати (Захід)`** and **`Вся Україна`** presets with accurate polygon-based `Current Map Center` detection.
  - 1-tap combined `z15` vector map (`.pmtiles`) + BRouter routing (`.rd5`) download, single-region update (`↻`), deduplicated batch **`Update All`**, and safe orphan `.rd5` cleanup on delete.
  - Seamless multi-region MapLibre GL `offline-osm://` PMTiles multiplexer with backwards compatibility for legacy/SAF `base.pmtiles` and contour overlays.
  - Background `ForegroundService` (`dataSync`) downloads with CPU/Wi-Fi locks, smart battery-optimization banner, atomic `.tmp` swaps, and 6-attempt HTTP `Range` (`206 Partial Content`) resume on mid-stream network drops.
- **Outdoor Vector & Satellite Hybrid Maps:**
  - Offline Protomaps v4 vector style with bundled Latin/Cyrillic PBF glyphs, offline Canvas 2D POI badge icons, and `z15` house numbers.
  - **`Esri Hybrid (Satellite + OSM)`** MapLibre GL base layer with distinct `track`, `path`/`footway`, `service`, and `cycleway` styling.
- **Garmin FIT Course Encoder & Direct Offline BLE Upload:**
  - Pure-JVM `.fit` course generator (elevation for ClimbPro, monotonic distance/timestamps, up to 200 turn cues, Cyrillic → ASCII transliteration).
  - Direct Garmin BLE upload via Multi-Link / MLR / COBS / GFDI verified on **Garmin Edge 530** and **Garmin Fenix 6 Sapphire** (immediate Course import without reboot, non-disruptive coexistence with Garmin Connect), plus Garmin-first BLE scanner with 8 s low-latency discovery.
  - Direct **`Open in Garmin Connect (.FIT)`** (`Intent.ACTION_VIEW`), Save `.FIT`, and Share `.FIT` / `.GPX`.
- **Foreground GPS & Compass HUD + Track Underlay:**
  - 1 Hz GPS + smoothed compass heading cone, Heading-Up 6-pane map rotation, remaining distance/ascent pill, and > 50 m off-track warning.
  - Offline GPX/KML/GeoJSON `Track Layer` underlay import via SAF file chooser and WebView loopback geolocation.
- **Production Release Hardening:** R8 minification & resource shrinking (~5.4 MB / 5.37 MB release APK), surgical ProGuard rules, HTTPS-only external network security policy (loopback-only cleartext), and safe local keystore signing support.
