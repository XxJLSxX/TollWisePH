# TollWise PH

An Android navigation app for the Philippines that compares routes by **travel time** and **toll cost (₱)**.

Pick a destination and TollWise shows up to three routes side by side: the fastest one, one that prefers expressways, and one that avoids tolls entirely. Each route has its estimated toll fee for your vehicle class. Routing runs **offline on the phone**. Only the map tiles and place search use the internet.

> **Built with Claude.** This whole project, including the app, the routing setup, the toll data pipeline, the tools and this README, was written with [Claude Code](https://claude.com/claude-code), Anthropic's AI coding assistant. I directed the work, tested the results and made the decisions. Claude wrote the code.

## Features

- **All the sensible routes**: *Fastest*, *Expressway* and *No toll*, plus routes through other nearby expressways. To Imus, for example, you see CAVITEX, Skyway → SLEX → MCX and SLEX → MCX side by side, each with its toll. Routes that come out the same are merged.
- **Toll estimates** for Class 1, 2 and 3 vehicles, from curated toll rate matrices. When a fare is unknown, the app says so instead of showing ₱0.
- **Choose your expressways**: switch Skyway, SLEX, STAR, NLEX, SCTEX, TPLEX, CAVITEX, CALAX and others on or off, and every route option avoids the ones you turned off. For example, switch SLEX off to take Skyway instead.
- **Toll plazas on the map**: yellow dots mark the plazas where you pay. Tap one for its fee and which RFID (Easytrip or Autosweep) to use.
- **Turn-by-turn navigation** with English voice prompts, a heading-up map with an arrow for your car, the route trimmed as you drive it, automatic rerouting when you leave the route, and arrival detection.
- **Number coding on EDSA**: set your plate's last digit and, on your coding day from 7–10 AM and 5–8 PM, routes avoid EDSA (tap the EDSA chip to use it anyway). Holidays and exemptions are not included.
- **Toll plaza alerts**: a notification and a voice prompt before each plaza, with the fee and RFID.
- **Offline routing** with [GraphHopper](https://www.graphhopper.com/) on an OpenStreetMap graph that ships inside the app.
- **Map** by [MapLibre](https://maplibre.org/) with [OpenFreeMap](https://openfreemap.org/) tiles.
- **Place search** with [Photon](https://photon.komoot.io/).

### Toll systems covered

NLEX + SCTEX, SLEX + Skyway 1/2 + MCX, Skyway Stage 3, STAR, TPLEX, CAVITEX and CALAX. Rates for NAIAX and C5 Link are in `tools/toll-data/`, but those systems aren't used yet because their plazas have no map location.

## Install

Download the latest `TollWisePH-vX.Y.Z.apk` from the [Releases](../../releases) page, open it on your phone and allow installs from that source. Versions follow [semantic versioning](https://semver.org/). Requirements:

- Android 8.0 (API 26) or newer
- About 245 MB for the APK, plus about 400 MB free space for the routing graph, which is unpacked on first launch
- Navigation runs while the app is open (the screen stays on). It does not keep guiding in the background.

The APK is signed with a debug key and is meant for personal sideloading.

## Project structure

| Module | What it is |
|---|---|
| `core/` | Pure Kotlin/JVM code shared by the app and the PC tools: routing profiles, a custom GraphHopper weighting, route geometry and the toll calculator. |
| `app/` | The Android app: Jetpack Compose UI, MapLibre map, location tracking, route engine. |
| `tools/graph-builder/` | PC command-line tool: builds the routing graph from the OSM extract, finds toll booths and generates `tolls.json`. |
| `tools/toll-data/` | Hand-maintained toll rate files and the plaza-to-OSM-booth mapping. |

Routing must give the same results on the PC and the phone, so all routing configuration lives in `core/routing`. GraphHopper custom models compile to bytecode at runtime, which doesn't work on Android, so the profiles use a hand-written `Weighting` instead.

## Building from source

The toolchain is self-contained: the JDK 21, Android SDK and Gradle caches live in a git-ignored `.devenv/` folder, and nothing is installed system-wide. On Windows (PowerShell):

```powershell
. .\env.ps1                                   # sets JAVA_HOME, ANDROID_SDK_ROOT, etc. for this shell only

# 1. Get the OpenStreetMap extract
#    https://download.geofabrik.de/asia/philippines-latest.osm.pbf  ->  data\

# 2. Build the routing graph and the toll data
.\gradlew.bat :graph-builder:run --args="build"    # -> data\app-assets\graph.zip (~2 min)
.\gradlew.bat :graph-builder:run --args="plazas"   # -> data\osm-toll-plazas.json
.\gradlew.bat :graph-builder:run --args="tolls"    # -> app\src\main\assets\tolls.json

# 3. Test and build the app
.\gradlew.bat :core:test
.\gradlew.bat :app:assembleRelease                 # -> releases\TollWisePH-v<version>.apk (the 5 newest are kept)
```

The `.devenv/` folder, the OSM data and the built graph are **not** in this repository because of their size. You need to provide a JDK 21 and an Android SDK yourself, or point `env.ps1` at your own installation.

Try a route and see its toll breakdown on the PC:

```powershell
.\gradlew.bat :graph-builder:run --args="route 14.5547 121.0244 16.4023 120.5960"
```

## Toll data

Rates come from the TRB-approved toll matrices as of **February 2026**, taken from expressway.ph. Every system is marked as an **estimate**. Known gaps:

- SLEX and STAR had a second-tranche increase on 1 July 2026 that is not included yet.
- Some plazas don't have a map location yet: the NAIAX, C5 Link and some CAVITEX and Skyway plazas, NLEX Valenzuela, and STAR Sto. Tomas.

To update rates, edit the `.txt` files in `tools/toll-data/` and run the `tolls` command. Never edit `tolls.json` by hand.

**Always check the actual toll fees before you travel.** This app is a personal project and isn't affiliated with the TRB or any expressway operator.

## Credits

- Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL)
- Map tiles by [OpenFreeMap](https://openfreemap.org/)
- Routing by [GraphHopper](https://github.com/graphhopper/graphhopper) (Apache 2.0)
- Map rendering by [MapLibre Native](https://github.com/maplibre/maplibre-native) (BSD 2-Clause)
- Geocoding by [Photon](https://photon.komoot.io/) (komoot)
- Code written with [Claude Code](https://claude.com/claude-code) by Anthropic
