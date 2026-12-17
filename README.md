# Road Copilot

Intelligent Android navigation, predictive curve and hazard voice copilot, OBD-II vehicle telemetry,
gear shift advisor, driving profiles, trip analytics, offline maps and Android Auto integration.

> Road Copilot is an informational driving assistant. It does not control the vehicle, is not an ADAS
> replacement, and never guarantees that a speed is safe. Always obey signs, speed limits and your own
> judgement. Do not operate the phone while driving.

## Repository layout

- `docs/ROAD_COPILOT_SPECIFICATION.tex` — full technical specification (architecture, algorithms, data
  models, limitations, phases, testing, extended offline/gear/profile and advanced intelligence
  scope). `docs/ADVANCED_INTELLIGENCE.tex` documents the eleven advanced intelligence systems. All
  subsystem documents and the living status file `docs/IMPLEMENTATION_PROGRESS.md` are in `docs/`.
- Pure Kotlin/JVM domain modules (no Android dependency, fully unit tested):
  `core:geo`, `curve-analysis`, `hazard-analysis`, `driving-profile`, `core:vehicle`, `gear-advisor`,
  `road-analysis`, `core:network`, `routing`, `driving-copilot`, `navigation`, `trip-analytics`,
  `offline-router`, `intelligence`.
- Android modules: `core`, `core:database` (Room), `core:location`, `core:audio`, `tts`, `obd`
  (Bluetooth Classic + BLE), `telemetry`, `vehicle-health`, `offline-maps` (WorkManager + MapLibre
  offline packs), `design-system` (Compose Material 3), `android-auto` (Car App Library), `settings`
  (DataStore), `app` (Hilt, UI, NavigationSessionManager, services).

## Build and test

Requirements: JDK 17+ (used JDK 21), Android SDK Platform 35, build-tools 35.0.0. `local.properties`
must point `sdk.dir` to the Android SDK (`/home/hdlrocha/android-sdk` here). Gradle runs with the JDK
configured in `gradle.properties` (`org.gradle.java.home`).

```bash
./gradlew test                 # 204 unit tests (JVM + Android local unit tests, 29 test classes)
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease # unsigned release APK
cd docs && pdflatex ROAD_COPILOT_SPECIFICATION.tex   # and each other .tex document
```

## Project website and APK downloads

The Vue 3 + Vite landing page lives in `site/`. It describes the app, documents the eleven advanced
intelligence systems and downloads APK files **directly from GitHub Releases** of this repository
(no APK binaries are hosted in the site or committed to git). It is published to GitHub Pages from
the `gh-pages` branch:

- Website: <https://hdlopesrocha.github.io/driver-copilot/>
- Releases and APKs: <https://github.com/hdlopesrocha/driver-copilot/releases>
- Latest debug APK (direct): <https://github.com/hdlopesrocha/driver-copilot/releases/latest/download/app-debug.apk>
- Latest unsigned release APK (direct): <https://github.com/hdlopesrocha/driver-copilot/releases/latest/download/app-release-unsigned.apk>

```bash
cd site
npm install
npm run build                  # copies docs/*.pdf into site/dist/docs and builds the static site
npm run dev                    # local preview at http://localhost:5173/driver-copilot/
```

APKs are built and attached to a GitHub Release by the workflow `.github/workflows/android-release.yml`
when a version tag is pushed (for example `v1.0.0`). The workflow publishes `app-debug.apk`,
`app-release-unsigned.apk` and `SHA256SUMS.txt`. The Vue download section queries the GitHub Releases
API (`/releases/latest`) and links to the release asset download URLs, with direct
`/releases/latest/download/<asset>` links as fallback. The release APK is unsigned and must be signed
by the user before installation.

## Main features (implemented)

- **OpenStreetMap navigation**: MapLibre Native map, Nominatim explicit search, OSRM and Valhalla
  providers, alternatives, avoid preferences, GPS tracking, confidence-based map matching, off-route
  detection and recalculation, route snapshots for offline reuse.
- **Road geometry engine**: resampling, Savitzky–Golay smoothing, signed curvature (heading derivative +
  Menger circumcircle cross-check), segmentation, five-level classification (very slight → very
  sharp), hairpins, tightening/opening/compound shapes, S-curves, reverse curves, consecutive sharp
  runs, confidence and provenance.
- **Hazard engine**: OSM tag extraction (explicit, never invented), corridor matching, geometry-derived
  hazards, elevation/gradient analysis (steep descents/climbs, abrupt changes, descent before sharp
  curve, mountain road), dedup with explicit-over-inferred precedence.
- **Predictive voice copilot**: dynamic speed-based lead distances, multi-stage announcements per
  verbosity, mandatory catch-up, every curve always announced (very slight included), sequence
  sentences, hazard batching/merging, interval wording, PT-PT and English, priority queue, audio focus
  and real Android TextToSpeech with language/voice availability checks.
- **Vehicle telemetry and diagnostics**: ELM327 protocol, Classic SPP + BLE GATT transports, 33 Mode 01
  PIDs, supported-PID discovery, unsupported/invalid/stale/disconnected states, speed-source manager
  (OBD vs GPS with explicit fallback and discrepancy), fuel estimates, DTC read/clear (explicit
  confirmation), readiness monitors, bilingual DTC knowledge base, health monitor, per-vehicle
  profiles, maintenance notes.
- **Gear shift advisor**: vehicle-specific RPM plans, predicted RPM from gear ratios, overspeed
  rejection, uphill/downhill/engine braking/curve-aware advice, automatic/CVT advice, EV/hybrid
  no-shift energy advice, hysteresis/cooldown, spoken recommendations and dashboard widget.
- **Driving profiles**: Smooth, Defensive, Normal, Dynamic and custom profiles; central profile engine
  feeding copilot, gear advisor, analytics, routing preferences and dashboard; safe bounds; profile
  history per trip and comparison analytics with sample-size caveats.
- **Trip analytics**: trip recording, driving events, curve analytics (entry/exit/min speed, lateral
  acceleration, braking before entry, warning delivered), trip reports, schematic track map, speed
  distribution, comparison with previous trip.
- **Offline**: downloadable regions (bbox, searched place, route corridor) with real OSM road network,
  routing graph (A* on-device with restrictions, one-way, access, alternatives) and optional MapLibre
  vector tile packs (OpenFreeMap terms enforced: ≤3,000 tiles / 50 MB per download, offline only where
  the source permits it), WorkManager queue with pause/resume/cancel/retry/update/delete, SHA-256
  integrity, freshness warnings, saved route snapshots with local re-analysis.
- **Portugal national offline pack**: self-contained country pack built from the official Geofabrik
  Portugal OSM extract (`tools/build_national_pack.py`): compact CSR graph of the classified national
  and regional road network (mainland + Azores/Madeira), compact A* offline router, and an own embedded
  simplified vector basemap (Natural Earth outline + classified roads) without Overpass/OpenFreeMap
  per-download limits. Downloaded/updated from GitHub Releases in *Mapas offline*; street-level
  details remain available through regions and route corridors.
- **Android Auto**: official Car App Library `NavigationTemplate`, `SurfaceCallback` schematic map from
  real route geometry, `NavigationManager` trip/navigation lifecycle, in-context alerts, shared TTS.
- **Advanced intelligence (`intelligence` + Inteligência UI screen)**:
  - *Predictive Road Intelligence*: 250 m / 500 m / 1 km / 2 km look-ahead adapted to speed, profile and
    confidence; coherent scenario understanding (S-bends, reverse curves, tightening/opening sequences,
    long-then-sharp, hairpins, descent-before-hairpin, mountain winding); grouped advisory sequence
    recommendations while every individual curve remains announced; legal limits kept distinct from
    advisory radius-based estimates.
  - *Personalised Driving Behaviour Learning*: local per-vehicle/profile RPM, gear/shift, acceleration,
    braking, smoothness, curve-approach and fuel-by-condition statistics; adaptive look-ahead, safe-clamped
    gear hint blended into the real gear advisor and learned fuel estimates; export/reset per vehicle or
    driver/delete, exclude trips, enable/disable; no cloud.
  - *Weather & Environmental Hazard Prediction*: Open-Meteo client + Room cache with timestamps,
    freshness/staleness and offline geometric fallback; estimates fog/visibility, potential ice, water
    accumulation, aquaplaning, lateral wind, landslide and flood risks with category, position, time,
    confidence, evidence, source and OBSERVED/FORECAST/INFERRED status; severity/confidence/profile-aware
    non-repetitive voice messages.
  - *Predictive Vehicle Diagnostics*: trend detection (battery/charging, cooling, lubrication, fuel trims,
    tyre pressures) plus DTC-based risks, worded cautiously, persisted and shown in the UI; high/critical
    new risks can be announced once.
  - *Intelligent Route Planning*: safety/comfort/efficiency/time/data-confidence/environment scoring per
    profile, learned fuel estimates, safety guard against modest time savings over materially lower
    safety; recommended route, scores, badges and warnings shown on the Navigation screen.
  - *Road Intelligence Memory*: local recurring road features and visited segments with recurrence/day
    confidence growth and age decay; labelled local-memory suggestions live/voice; add notes, dismiss,
    delete, clear.
  - *3D Trip Recording & Replay*: throttled frames with GPS/route elevation, local 3D coordinates, markers
    (announcements, environmental risks, events), persisted replay frames and a Compose 3D perspective
    player with playback controls in Trips and the Simulator.
  - *Vehicle Learning & Calibration*: gear/RPM relations, idle, cruise band, shift points and fuel-rate
    model; proposal with consistency check against configured ratios; explicit confirmed apply; reset.
  - *Confidence Engine*, *Predictive Context Engine* (situation, risk level, priorities, voice budget) and
    *Co-driver Simulator* (virtual drive through the real CopilotEngine, stats, 3D preview and announcement
    log) complete the eleven-system layer. Room schema v4 with explicit `MIGRATION_3_4`; Settings control
    learning, weather, weather endpoint and cache minutes.

## Data sources, attribution and privacy

- Map data © OpenStreetMap contributors, ODbL 1.0. Attribution is shown on the phone map and on the
  Android Auto surface.
- Default online services (all configurable in Settings): OSRM demo server, Valhalla public server
  (optional), Nominatim (explicit searches only, no autocomplete, 1 req/s), Overpass API, OpenTopoData
  (SRTM 30 m), Open-Meteo weather (keyless; current coordinates sent only when weather is enabled),
  OpenFreeMap vector tiles/style. These public services have usage limits and no guarantees; production
  deployments should use self-hosted or commercial endpoints.
- The OSM Foundation tile servers are never used. A custom raster tile source can only be downloaded
  offline after the user confirms the provider permits it.
- Local-first privacy: location, telemetry, trips, diagnostics and the intelligence layer's learned
  statistics, calibrations, road memory, predictive risks and 3D replays stay on the device. There is no
  telemetry upload. External requests occur only for features the user invokes (routing, explicit
  search, Overpass corridor/region, elevation sampling, map tiles, and weather coordinates to the
  configured weather provider when weather is enabled). No API keys are embedded.
- Request User-Agent: `RoadCopilot/1.0 (Android; com.roadcopilot.app)`.

## Permissions

- `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`: GPS tracking, map matching, trip recording.
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `POST_NOTIFICATIONS`: active navigation with the
  screen off (foreground service started from the visible activity).
- `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` (API 31+), legacy `BLUETOOTH`/`BLUETOOTH_ADMIN` (≤ API 30):
  OBD-II adapters.
- `INTERNET`, `ACCESS_NETWORK_STATE`: configurable online providers.
- `androidx.car.app.NAVIGATION_TEMPLATES`, `androidx.car.app.ACCESS_SURFACE`: Android Auto navigation.

## Development mode

Enable in Settings → Developer mode: simulated GPS along the planned route with adjustable speed and
optional GPS dropout, mock OBD-II adapter with simulated vehicle telemetry (all samples tagged
`SIMULATION` and badged in the UI), curve/hazard debug overlays and audio tests. Developer mode is off
by default; simulation and mock OBD are disabled unless developer mode is enabled and both relevant
toggles are on.

## Known limitations (see `docs/IMPLEMENTATION_PROGRESS.md` for the full list)

- Manual UI smoke testing was performed on an Android 15 (API 35) x86_64 emulator (all menus,
  Inteligência tabs, live search/routing/weather/map, simulated navigation, trips/3D replay, mock OBD,
  offline saved route and settings), and Android Auto was exercised with Android Auto 18 and the
  Desktop Head Unit 2.0 (launcher, inactive/active navigation template and surface, arrival,
  host-initiated stop); automated instrumented/Compose tests and real hardware validation (OBD
  adapters, Android Auto head units) remain outstanding.
- Offline routing is a local car-profile A* engine over downloaded OSM data (Valhalla/GraphHopper are
  not embedded); no offline elevation for newly calculated offline routes; offline rectangles are
  capped at 1,500 km²; tile updates replace data rather than applying deltas. The Portugal national
  pack covers the classified road network (motorways, trunk, primary, secondary, tertiary and links),
  not residential/service/track streets; its offline analysis is geometry-based (mapped OSM hazard
  tags/speed limits come from downloaded region/corridor data). The pack is ~54 MB compressed (~120 MB
  installed), requires loading the compact graph into memory for offline routing and uses
  `largeHeap`.
- Manufacturer-specific OBD parameters (TPMS, transmission temperature, true gear, oil pressure,
  battery SoC, EV data) are not decoded unless exposed through a validated extension; generic OBD-II
  does not provide them and the app shows them as unavailable.
- In-progress trips are persisted at finish only; GPS accuracy is not yet displayed; release build is
  unsigned and unminified.
- Planned-route ranking uses geometry-only local analysis until full corridor/elevation analysis occurs
  at navigation start; predictive diagnostic trends are in-memory during drives (DTC risks and vehicle
  calibration persist); excluding a past trip rebuilds behaviour learning but does not retroactively
  remove road-memory entries; SIMULATOR gear/RPM values are approximate when ratios are unconfigured;
  weather is current+hourly forecast from Open-Meteo plus local cache history (no weather archive).
