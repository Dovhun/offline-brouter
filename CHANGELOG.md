# Changelog

All notable changes to **Offline BRouter (Android)** are documented in this file.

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
