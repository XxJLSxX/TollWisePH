# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

TollWise PH is a native Android navigation app for the Philippines that compares routes by travel time and **toll cost (₱)**. It routes **on the device** (GraphHopper, offline) and computes tolls from curated toll matrices.

## Environment: everything is self-contained

The JDK 21, Android SDK, Gradle caches and emulator images live in `.devenv/`, which is git-ignored. Nothing is installed system-wide. **Start every shell with `. .\env.ps1`** (PowerShell). It sets `JAVA_HOME`, `ANDROID_SDK_ROOT`, `ANDROID_USER_HOME`, `GRADLE_USER_HOME` and `PATH` for that session only. Never install tools globally or change global environment variables. The user asked for this.

## Commands (from this folder, after `. .\env.ps1`)

```powershell
.\gradlew.bat :core:test                                   # unit tests (toll calculator, route progress)
.\gradlew.bat :core:test --tests "*TollCalculatorTest*"    # one test class
.\gradlew.bat :app:assembleDebug                           # APK -> app\build\outputs\apk\debug\
adb install -r app\build\outputs\apk\debug\app-debug.apk

# PC-side data tools (tools/graph-builder). They run on the JVM and don't need the Android SDK.
.\gradlew.bat :graph-builder:run --args="build"     # data\philippines-latest.osm.pbf -> data\graph + data\app-assets\graph.zip (~2 min)
.\gradlew.bat :graph-builder:run --args="plazas"    # OSM toll booths -> data\osm-toll-plazas.json
.\gradlew.bat :graph-builder:run --args="tolls"     # tools\toll-data\*.txt -> app\src\main\assets\tolls.json
.\gradlew.bat :graph-builder:run --args="route 14.5547 121.0244 16.4023 120.5960"   # route + toll breakdown on the PC
.\gradlew.bat :graph-builder:run --args="roads fastest LAT1 LON1 LAT2 LON2"         # where a route changes road/toll status
```

Emulator (AVD `TollWisePixel`, stored in `.devenv`): `emulator -avd TollWisePixel -no-snapshot -gpu swiftshader_indirect -feature -Vulkan -memory 4096`. With Vulkan on, the emulator's GPU hangs ("Timeout when waiting for the Qsri fence"). Fake GPS with `adb emu geo fix LON LAT` (longitude first). For screenshots use `adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png <file>`: piping `exec-out` through PowerShell corrupts the PNG.

The OSM extract comes from `https://download.geofabrik.de/asia/philippines-latest.osm.pbf` and is saved to `data/`. After a new extract, run `build`, then `plazas`, then `tolls`.

## Architecture

Gradle modules: `:core` (pure JVM, shared), `:graph-builder` (`tools/graph-builder`, PC tool), `:app` (Android).

**Routing must match exactly between the PC and the phone.** `core/routing` holds the single source of truth:
- `Profiles.kt`: the three profiles (fastest, expressway, no_toll) and the encoded values. Changing either means rebuilding the graph.
- `TollWiseWeighting.kt`: a hand-written `Weighting`, plus `TollWiseHopper`. GraphHopper custom models are compiled to JVM bytecode with Janino at runtime, which **does not work on Android**, so profiles must never use custom models. `TollWiseHopper` also overrides `checkProfilesConsistency`, because GraphHopper's import step needs the empty default custom model.
- `HopperFactory.kt`: the one place a GraphHopper instance is configured. The app uses `memoryMapped = true`.
- `RouteGeometry.kt`: turns a GraphHopper path into points plus per-segment "on toll road" flags (`toll=all` or `road_class=motorway`).

**Toll pipeline:** `tools/toll-data/*.txt` holds the rate files (grid or pair format, one or more systems per file), and `plazas.txt` maps each plaza name to OSM booths (`Name`, `Name near LAT,LON`, `@LAT,LON` for unnamed booth clusters, `!LAT,LON` for virtual plazas at system handovers). The `tolls` command generates `app/src/main/assets/tolls.json`. Edit the `.txt` files, never the JSON.
- `core/toll/TollCalculator.kt` matches booths within `radiusM` of route segments that are on toll roads. In a CLOSED system the first plaza passed is the entry and the last is the exit (plazas in between are ignored), and lookups try the reverse pair too. If a closed system gets only one hit and it is within 1 km of another system's plaza, it counts as a junction handover. A missing fare is shown as unknown, never as ₱0.
- Integrated systems are modelled as one system: NLEX+SCTEX; SLEX+Skyway 1/2+MCX.

**App** (`app/src/main/java/ph/tollwise`): a manual DI container lives in `TollWiseApp.kt`. Its parts:
- `GraphInstaller`: the graph ships in the APK as `assets/graph.zip` (from `data/app-assets`, configured in `app/build.gradle.kts`). On first launch and after each app update it is unpacked to `filesDir/graph`.
- `RouteEngine`: routes all profiles and merges identical routes.
- `MainViewModel`: one `UiState`; follow mode uses `core/geo/RouteProgress`.
- UI: Compose, with MapLibre (OpenFreeMap tiles) wrapped in `MapLibreView.kt`. Use the `android-sdk-opengl` artifact: the default `android-sdk` is Vulkan-only and crashes ("No Vulkan compatible GPU found") on devices and emulators without Vulkan. The blue location dot is a plain GeoJSON circle layer fed from the app's own Fused Location fixes. MapLibre's LocationComponent is not used.
- `RouteEngine.load()` runs a throwaway warm-up route, and the three profiles are routed in parallel. A first query on a cold process otherwise takes seconds.
- Place search: Photon (komoot).

## Toll data caveats

Rates are the TRB matrices as of February 2026, taken from expressway.ph, and every system is marked `estimated`. SLEX and STAR had a second-tranche increase on 1 July 2026 that is **not** included yet; see the notes in `slex.txt` and `star.txt`. Plazas that `tolls` reports as "no location" need entries in `plazas.txt`: currently the NAIAX, C5 Link and some CAVITEX and Skyway plazas, NLEX Valenzuela, and STAR Sto. Tomas.
