# Third-Party Notices

This project's own source code is licensed under the MIT License (see `LICENSE`).
The application builds against or bundles the following third-party libraries, assets, and data sources, each governed by its own license terms:

## JVM / Android Dependencies (`app/build.gradle.kts`)

| Library | Version | License | Source |
| :--- | :--- | :--- | :--- |
| **BRouter (`brouter-core`)** | `v1.7.11` | MIT License | https://github.com/abrensch/brouter |
| **Garmin FIT SDK (Java)** (`com.garmin:fit`) | `21.223.0` | Garmin FIT SDK License Agreement (Garmin Canada Inc.) | https://developer.garmin.com/fit/ |
| **NanoHTTPD** (`org.nanohttpd:nanohttpd`) | `2.3.1` | BSD-3-Clause | https://github.com/NanoHttpd/nanohttpd |
| **Gson** (`com.google.code.gson:gson`) | `2.12.1` | Apache License 2.0 | https://github.com/google/gson |
| **Kotlin Coroutines** (`kotlinx-coroutines-android`) | `1.10.2` | Apache License 2.0 | https://github.com/Kotlin/kotlinx.coroutines |
| **AndroidX (`core-ktx`, `appcompat`, `webkit`)** | `1.16.0` / `1.7.1` / `1.13.0` | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| **Material Components for Android** | `1.12.0` | Apache License 2.0 | https://github.com/material-components/material-components-android |
| **Google Play Services Location** | `21.3.0` | Android Software Development Kit License Agreement | https://developers.google.com/android/guides/overview |
| **JUnit 4** (`junit:junit`, test only) | `4.13.2` | Eclipse Public License 1.0 | https://junit.org/junit4/ |

> **Note on Garmin FIT SDK (`com.garmin:fit`):** The Garmin FIT Java SDK is resolved from Maven Central at build time and is NOT covered by the MIT License of this repository. Use and redistribution of the FIT SDK binary remain subject to the Garmin FIT SDK License Agreement published by Garmin Canada Inc.

## Bundled Web Assets (`app/src/main/assets/`)

| Asset | Version / Notes | License | Source |
| :--- | :--- | :--- | :--- |
| **brouter-web** (`dist/`, `index.html`, routing profiles) | `0.18.1` + upstream `brouter` `v1.7.11` `.brf` profiles & `lookups.dat` | MIT License | https://github.com/nrenner/brouter-web |
| **MapLibre GL JS** (`vendor/maplibre-gl.js`, `vendor/maplibre-gl.css`) | `v4.7.1` | BSD-3-Clause | https://github.com/maplibre/maplibre-gl-js |
| **maplibre-gl-leaflet** (`vendor/leaflet-maplibre-gl.js`) | — | ISC License | https://github.com/maplibre/maplibre-gl-leaflet |
| **PMTiles JS** (`vendor/pmtiles.js`) | `v3` | BSD-3-Clause | https://github.com/protomaps/PMTiles |
| **Noto Sans PBF Font Glyphs** (`fonts/Noto Sans Regular`, `Noto Sans Medium`) | Latin + Extended Latin + Cyrillic PBF ranges | SIL Open Font License 1.1 | https://fonts.google.com/noto |
| **Font Awesome** (`dist/fonts/`, bundled via brouter-web) | `4.x` | SIL OFL 1.1 (fonts) / MIT (CSS) | https://fontawesome.com |

## Map Data & Imagery Attributions

- **OpenStreetMap:** Offline vector tiles (via Protomaps builds) and BRouter routing segments are derived from OpenStreetMap data — `© OpenStreetMap contributors`, licensed under the [Open Database License (ODbL)](https://opendatacommons.org/licenses/odbl/).
- **BRouter Segments (`brouter.de`):** Pre-built `.rd5` offline routing segments are downloaded on demand from `https://brouter.de/brouter/segments4/`; all route calculation runs 100% locally on-device.
- **Esri World Imagery:** Online satellite imagery layer (`Esri World Imagery` and `Esri Hybrid`) is served from ArcGIS Online — `Tiles © Esri`.
