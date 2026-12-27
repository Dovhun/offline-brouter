# Offline BRouter (Android)

**English** | [Українська](README.uk.md)

Lightweight (~5.9 MB / 5.90 MB release APK), 100% offline Android cycling and hiking route planner powered by **BRouter**, **MapLibre GL**, and **PMTiles (`z15`)**, with **Esri Hybrid** satellite overlay and direct binary `.fit` course sync to **Garmin** devices over Bluetooth Low Energy (BLE) — no internet and no Garmin Connect required.

Repository: [https://github.com/Dovhun/offline-brouter](https://github.com/Dovhun/offline-brouter) · [Changelog](CHANGELOG.md)

### Screenshots

| Esri Hybrid (Satellite + OSM) | Ukrainian Regions Manager | Direct Garmin BLE Upload |
| :---: | :---: | :---: |
| ![Esri Hybrid](docs/screenshots/hybrid.png) | ![Ukrainian Regions](docs/screenshots/regions.png) | ![Garmin BLE](docs/screenshots/garmin_ble.png) |

---

## Key Features

- **1-Tap Ukrainian Oblasts:** All **24 Ukrainian Oblasts + AR Crimea**, plus curated **`Карпати (Захід)` (Carpathians West)** and **`Вся Україна` (All Ukraine)** packs. One tap downloads both full-detail **`z15`** vector maps (including house numbers, shops, and POIs) and BRouter **`.rd5`** routing segments together.
- **Seamless Multi-Region PMTiles Multiplexing:** Install multiple adjacent oblasts — the app multiplexes them into a single continuous vector map (`offline-osm://`) with no manual file switching.
- **Single & Batch Atomic Updates (`↻` and `Update All`):** Refresh maps and routing for a single oblast or batch-update all installed regions in one pass (shared `.rd5` tiles are downloaded only once). All installs and updates write to `.tmp` and swap atomically so cancellation or errors never corrupt installed offline data.
- **Screen-Off Resilient Background Downloads:** Downloads run inside a `dataSync` `ForegroundService` with CPU/Wi-Fi wake locks, automatic `.rd5` HTTP `Range` (`206 Partial Content`) resume on mid-stream drops, and a 1-tap battery-optimization banner when Android restricts background usage.
- **Outdoor Vector & Satellite Map Layers:** **`Offline Vector (PMTiles)`**, **`Esri Hybrid (Satellite + OSM)`** (clearly separating wide dirt/forest `track` roads in yellow, narrow `path`/`footway` trails in orange, `service` lanes in off-white with dark casing, and `cycleway` in cyan), `Esri World Imagery`, `OpenStreetMap`, `OpenTopoMap`, and overlays (hillshading, waymarked cycling/hiking routes, and local contour PMTiles).
- **Full Offline BRouter Routing:** Bundled authentic upstream profiles (`trekking`, `fastbike`, `fastbike-verylowtraffic`, `gravel`, `mtb`, `hiking-mountain`, `shortest`, `car-vario`) plus custom `.brf` profile import via Android SAF. If an area's `.rd5` segment is missing, a smart banner suggests the matching oblast and offers 1-tap in-place `.rd5` segment download with automatic local rerouting once downloaded.
- **Direct Offline Garmin BLE `.fit` Course Sync:** Built-in Garmin FIT Course encoder (DEM elevation for **ClimbPro**, monotonic timestamps, up to 200 turn-by-turn cues, Cyrillic-to-ASCII transliteration) and direct BLE transfer via Garmin Multi-Link / GFDI — courses appear immediately in **Courses** without rebooting the device or stopping Garmin Connect. Also includes `Open in Garmin Connect (.FIT)`, Save `.FIT` to Downloads, and `.GPX` sharing.
- **Track Underlay & Foreground GPS HUD:** Import `.gpx` / `.kml` / `.geojson` tracks as a separate reference overlay (`Track Layer`), plus a lightweight foreground GPS & compass HUD with **Heading-Up** map rotation, remaining distance/ascent, and > 50 m off-track alert.
- **Bilingual `EN / UK` UI (`System / Українська / English`):** Instant in-app language switcher (`EN` / `УК`) right in the top navbar covering native sheets, foreground download notifications, custom map overlays, top-bar `Export` / `Import`, and `Import` modals while preserving map viewport, active base layer, profile, and route across switches.
- **`Advanced` Tab for Power Users:** Download arbitrary map viewports (`z15` map + routing for trips outside Ukraine), manage individual `.rd5` tiles manually, edit the Protomaps source URL, and attach local base or contour `.pmtiles` files with zero copying via SAF.

---

## Installation

1. Download the latest signed APK (`brouter.apk`) from GitHub Releases:
   **[https://github.com/Dovhun/offline-brouter/releases/latest](https://github.com/Dovhun/offline-brouter/releases/latest)**
2. Open the APK on your Android device and allow installing from unknown sources if prompted.
3. **Google Play Protect note:** Because this APK is freshly signed and distributed directly via GitHub (outside Google Play), Play Protect may prompt you to scan the app on first install — tap **"Scan app"** (or **"Install anyway"** after scanning).
4. **Auto-updates via Obtainium:** Add `https://github.com/Dovhun/offline-brouter` to [Obtainium](https://github.com/ImranR98/Obtainium) to track and install new releases automatically.

---

## First Launch

1. Tap the green **Offline Data Manager** button in the bottom-right corner of the map.
2. If the battery-optimization banner appears, tap **"Allow"** (`Дозволити`) to grant unrestricted battery access so multi-minute downloads survive locking the screen.
3. Select your region (or use the **Current Map Center** card, which automatically detects the oblast under the map center) and tap **Download**.
4. Once downloaded, make sure **Offline Vector (PMTiles)** or **Esri Hybrid (Satellite + OSM)** is selected in the Layers panel — you are ready to plan routes and sync to Garmin completely offline in airplane mode.

---

## Garmin BLE Compatibility

| Device | Status | Field Verification |
| :--- | :---: | :--- |
| **Garmin Edge 530** | Verified | 100+ km route (108.7 km / 200 turn cues), immediate import into Courses via `(BLE)Edge 530` |
| **Garmin Fenix 6 Sapphire / Pro** | Verified | Routes up to 500 km, immediate import into Courses without reboot and without stopping Garmin Connect |
| **Edge 540 / 840 / 1040, Fenix 7 / 8, Forerunner, Instinct** | Feedback welcome | Uses the same Garmin Multi-Link / GFDI protocol — please share test results in [GitHub Issues](https://github.com/Dovhun/offline-brouter/issues)! |

> **Tip:** Your Garmin device should already be paired in Android Bluetooth settings before uploading (on Edge units, connect to the BLE profile such as `(BLE)Edge 530` / `BLE_Edge 530`, not Bluetooth Classic `BT_`). If a BLE session conflict with Garmin Connect occurs, the upload dialog automatically reveals a 1-tap shortcut to Garmin Connect's App Info screen so you can force-stop or pause it cleanly.

---

## Build from Source

Requirements: **JDK 17**, **Android SDK (API 35)**, **Node.js 20+** (for JS syntax checks).

```bash
# Run all JVM unit tests and build debug APK
./gradlew testDebugUnitTest assembleDebug
```

For a signed, R8-minified release APK:
1. Copy `keystore.properties.example` to `keystore.properties` (git-ignored) and fill in your keystore path and credentials (or set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` environment variables).
2. Run:
```bash
./gradlew testDebugUnitTest assembleRelease
```

---

## Credits & Open-Source Components

- **BRouter** (`brouter-core`) — offline routing engine (Arndt Brenschede)
- **brouter-web** — web route-planning UI (Norbert Renner & contributors)
- **MapLibre GL JS** & **maplibre-gl-leaflet** — hardware-accelerated WebGL vector map rendering
- **Protomaps / PMTiles** — single-file vector tile archive format and daily builds
- **OpenStreetMap** — map data (`© OpenStreetMap contributors`, ODbL)
- **Esri** — `Esri World Imagery` satellite tiles

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for full third-party license details (including the Garmin FIT SDK license). Original project code is licensed under the [MIT License](LICENSE).
