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
.\gradlew.bat :app:assembleRelease                         # APK -> releases\TollWisePH-v<version>.apk (newest 5 kept)
adb install -r app\build\outputs\apk\debug\app-debug.apk

# PC-side data tools (tools/graph-builder). They run on the JVM and don't need the Android SDK.
.\gradlew.bat :graph-builder:run --args="build"     # data\philippines-latest.osm.pbf -> data\graph + data\app-assets\graph.zip (~2 min)
.\gradlew.bat :graph-builder:run --args="plazas"    # OSM toll booths -> data\osm-toll-plazas.json
.\gradlew.bat :graph-builder:run --args="tolls"     # tools\toll-data\*.txt -> app\src\main\assets\tolls.json
.\gradlew.bat :graph-builder:run --args="route 14.5547 121.0244 16.4023 120.5960"   # route + toll breakdown on the PC
#   add avoid=SKYWAY,SLEX to avoid expressways, prefer=SLEX to favour one, alts to list the alternatives the app offers,
#   steps to print turn-by-turn, track=FILE to write a fake-GPS track
.\gradlew.bat :graph-builder:run --args="expressways"   # re-classify edges into edge_expressway.bin (after editing Expressway.match) and re-zip
.\gradlew.bat :graph-builder:run --args="roads fastest LAT1 LON1 LAT2 LON2"         # where a route changes road/toll status
```

Emulator (AVD `TollWisePixel`, stored in `.devenv`): `emulator -avd TollWisePixel -no-snapshot -gpu swiftshader_indirect -feature -Vulkan -memory 4096`. With Vulkan on, the emulator's GPU hangs ("Timeout when waiting for the Qsri fence"). With SwiftShader, map text (place names, plaza labels) does not render: check labels on a real phone. Fake GPS with `adb emu geo fix LON LAT` (longitude first); to simulate a drive, write a track with `route ... track=FILE` and replay its lines one per second. Voice prompts are logged under the `VoiceGuide` tag. For screenshots use `adb shell screencap -p /sdcard/s.png; adb pull /sdcard/s.png <file>`: piping `exec-out` through PowerShell corrupts the PNG.

The OSM extract comes from `https://download.geofabrik.de/asia/philippines-latest.osm.pbf` and is saved to `data/`. After a new extract, run `build`, then `plazas`, then `tolls`.

## Releases

- Versions use semantic versioning, MAJOR.MINOR.PATCH. The version is set in one place, `appVersion` in `app/build.gradle.kts`, and `versionCode` is derived from it (MAJOR×10000 + MINOR×100 + PATCH). Bump it for every release you hand out. The current version is 0.0.3.
- `assembleRelease` copies the APK to `releases/TollWisePH-v<version>.apk` and deletes all but the 5 newest versions, ordered by version number, not file date. `releases/` is git-ignored because the APKs are bigger than GitHub's 100 MB file limit. Publish them as GitHub Releases.

## Architecture

Gradle modules: `:core` (pure JVM, shared), `:graph-builder` (`tools/graph-builder`, PC tool), `:app` (Android).

**Routing must match exactly between the PC and the phone.** `core/routing` holds the single source of truth:
- `Profiles.kt`: the three profiles (fastest, expressway, no_toll) and the encoded values. Changing either means rebuilding the graph.
- `TollWiseWeighting.kt`: a hand-written `Weighting`, plus `TollWiseHopper`. GraphHopper custom models are compiled to JVM bytecode with Janino at runtime, which **does not work on Android**, so profiles must never use custom models. `TollWiseHopper` also overrides `checkProfilesConsistency`, because GraphHopper's import step needs the empty default custom model.
- `HopperFactory.kt`: the one place a GraphHopper instance is configured. The app uses `memoryMapped = true`. Every profile has CH (instant routing) and LM (landmarks, one `fastest` preparation shared by all profiles, `Profiles.LANDMARKS` = 8, about 70 MB unzipped).
- `Expressways.kt`: the `Expressway` enum (SKYWAY, SKYWAY3, SLEX, MCX, STAR, NLEX, SCTEX, TPLEX, CAVITEX, CALAX, NAIAX, C5LINK, CLLEX, and EDSA, which is `tolled = false` and exists for number coding) and `Expressway.match(name, lat)`, which classifies OSM road names. The Skyway stage is decided by latitude. The graph builder stores one code byte per edge in `edge_expressway.bin` inside the graph folder. Codes must never be renumbered; after adding one, run `expressways` (it rewrites the file and re-zips the graph). `tollSystem` maps each expressway to its system id in `tolls.json`; `Expressway.missingFees` lists tolled expressways driven for at least 1 km on toll road with no plaza of their system on the route, and the app shows their fee as unknown.
- Avoiding expressways: `GHRequest.applyAvoid(avoid, prefer)` sets `ch.disable` and the `avoid_expressways` / `prefer_expressways` hints, so the request runs on LM. `TollWiseWeighting` returns infinity for avoided edges, and with a prefer set multiplies every other edge by `PREFER_PENALTY` (2). Weights only ever grow, so the `fastest` landmarks stay valid lower bounds. That takes about 0.1 s on the PC and about 1.3 s on the emulator. Requests that avoid and prefer nothing still use CH.
- `RouteAlternatives.kt`: the extra options next to the three profiles. `candidates` picks up to 6 tolled expressways that are near the trip (`TollWiseHopper.expresswaySamples`, one point per ~2 km cell), cover at least 15% of it in the trip's direction, and aren't used by the profile routes yet. Each is tried with `prefer`, and kept if it really uses that expressway, isn't too slow (`tooSlow`) and uses a new set of tolled expressways (`key`). Makati → Imus gives CAVITEX plus Skyway → SLEX → MCX and SLEX → MCX.
- `RouteGeometry.kt`: turns a GraphHopper path into points, per-segment "on toll road" flags (`toll=all` or `road_class=motorway`), per-segment expressway codes (from the `edge_id` path detail) and turn-by-turn `NavStep`s from `path.instructions`. Step point indices refer to the route points.
- `core/nav/Navigation.kt`: `NavGuide` maps the distance along the route to the next maneuver, the remaining time (from per-step times) and the route bearing, and decides when to speak: early (1 km on expressways, 400 m elsewhere), close (300/120 m) and at the turn. Each prompt is spoken once. It is unit-tested.

**Toll pipeline:** `tools/toll-data/*.txt` holds the rate files (grid or pair format, one or more systems per file), and `plazas.txt` maps each plaza name to OSM booths (`Name`, `Name near LAT,LON`, `@LAT,LON` for unnamed booth clusters, `!LAT,LON` for virtual plazas at system handovers). The `tolls` command generates `app/src/main/assets/tolls.json`. Edit the `.txt` files, never the JSON.
- `core/toll/TollCalculator.kt` matches booths within `radiusM` of route segments that are on toll roads. In a CLOSED system the first plaza passed is the entry and the last is the exit (plazas in between are ignored), and lookups try the reverse pair too. `TollBreakdown.stops` holds only the plazas that matter to the driver (barriers, and each closed system's entry and exit). The map dots and the navigation alerts use `stops`, never `plazas`. If a closed system gets only one hit and it is within 1 km of another system's plaza, it counts as a junction handover. A missing fare is shown as unknown, never as ₱0.
- Integrated systems are modelled as one system: NLEX+SCTEX; SLEX+Skyway 1/2+MCX.

**App** (`app/src/main/java/ph/tollwise`): a manual DI container lives in `TollWiseApp.kt`. Its parts:
- `GraphInstaller`: the graph ships in the APK as `assets/graph.zip` (from `data/app-assets`, configured in `app/build.gradle.kts`). On first launch and after each app update it is unpacked to `filesDir/graph`.
- `RouteEngine`: routes all profiles and merges identical routes.
- `MainViewModel`: one `UiState`. Routing shows the profile routes first, then `RouteEngine.alternatives` appends the extra options (`findingMore`, about 2 s on the emulator). Use `attempt { }`, not `runCatching`, around suspend calls: `runCatching` catches the cancellation of a superseded job (that was the "Search unavailable: mp2" bug, `mp2` being R8's name for the cancelled coroutine). Number coding: `core/coding/NumberCoding` (weekdays 7–10 AM and 5–8 PM, plate digits 1-2 Monday … 9-0 Friday, holidays not modelled) and the plate digit in `SettingsStore`. When the best route is on EDSA during the user's window, the route is redone without EDSA (unless the user tapped the EDSA chip); routes on EDSA in a window get a `codingNote`. Follow mode uses `core/geo/RouteProgress` and `NavGuide`. Being more than 50 m off the route (or 1.5× the GPS accuracy) for 3 fixes triggers a reroute, at most once every 15 s, with the same profile and avoid set. The driven part of the trip is kept in `RouteOption.drivenPoints` so that tolls (for example a closed-system entry) still count after a reroute, and `tollOffsetM` converts the toll distances. Arrival is less than 30 m to go.
- `nav/VoiceGuide` (Android TextToSpeech, English) and `nav/TollAlerts` (notification channel `toll_alerts`, one notification replaced per plaza: 500 m before an entry, 1 km before an exit or barrier). The `POST_NOTIFICATIONS` permission is requested when Start is tapped. There is no foreground service: guidance runs while the app is open, and the screen is kept on.
- UI: Compose, with MapLibre (OpenFreeMap tiles) wrapped in `MapLibreView.kt`. Use the `android-sdk-opengl` artifact: the default `android-sdk` is Vulkan-only and crashes ("No Vulkan compatible GPU found") on devices and emulators without Vulkan. The location is a plain GeoJSON layer fed from the app's own Fused Location fixes: a dot until the direction of travel is known, then an arrow drawn as a fill polygon (sized from the zoom), because icon/symbol layers don't render on the SwiftShader emulator. MapLibre's LocationComponent is not used. While following, the route line starts at the car (`remaining`), and the other options, the start dot and passed plazas are hidden.
- `RouteEngine.load()` runs a throwaway warm-up route, and the three profiles are routed in parallel. A first query on a cold process otherwise takes seconds.
- Place search: Photon (komoot).

## Toll data caveats

Rates are the TRB matrices as of February 2026, taken from expressway.ph, and every system is marked `estimated`. SLEX and STAR had a second-tranche increase on 1 July 2026 that is **not** included yet; see the notes in `slex.txt` and `star.txt`. Plazas that `tolls` reports as "no location" need entries in `plazas.txt`: currently the NAIAX, C5 Link and some Skyway plazas, and CAVITEX's C5 Rd. Ext. (Bacoor/Zapote is a virtual `!` point at the end of the R-1 Extension's toll road), NLEX Valenzuela, and STAR Sto. Tomas.
