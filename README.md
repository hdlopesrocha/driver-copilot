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
./gradlew test                 # 318 unit tests (JVM + Android local unit tests, 45 test classes)
./gradlew :app:assembleRelease # signed release APK (releases never publish debug builds)
./gradlew :app:assembleDebug   # optional local development build only
cd docs && pdflatex ROAD_COPILOT_SPECIFICATION.tex   # and each other .tex document
```

## Project website and APK downloads

The Vue 3 + Vite landing page lives in `site/`. It describes the app, documents the eleven advanced
intelligence systems and downloads APK files **directly from GitHub Releases** of this repository
(no APK binaries are hosted in the site or committed to git). It is published to GitHub Pages from
the `gh-pages` branch:

- Website: <https://hdlopesrocha.github.io/road-copilot/>
- Releases and APKs: <https://github.com/hdlopesrocha/road-copilot/releases>
- Latest signed release APK (direct): <https://github.com/hdlopesrocha/road-copilot/releases/latest/download/RoadCopilot-latest.apk>
- Versioned release APK pattern: `RoadCopilot-vX.Y.Z.apk` (for example `RoadCopilot-v1.4.1.apk`)

```bash
cd site
npm install
npm run build                  # copies docs/*.pdf into site/dist/docs and builds the static site
npm run dev                    # local preview at http://localhost:5173/road-copilot/
```

APKs are built and attached to a GitHub Release by the workflow `.github/workflows/android-release.yml`
when a version tag is pushed (for example `v1.4.1`). The workflow builds only the release variant
(`isDebuggable = false`) and publishes `RoadCopilot-vX.Y.Z.apk` (from the tag), a
`RoadCopilot-latest.apk` alias, `portugal-national-pack.zip` and `SHA256SUMS.txt`; debug APKs are
never published. Release assets are named `RoadCopilot-vX.Y.Z.apk` across all releases. Additional European
country/rally packs are built on demand by `.github/workflows/europe-maps.yml` (Actions → *European
offline maps* → *Run workflow*, choosing comma-separated Geofabrik slugs such as `spain,luxembourg`
and `standard`, `rally` or `both`) and attached to the `maps-europe` release. The Vue download section queries the GitHub Releases
API (`/releases/latest`) and links to the release asset download URLs, with direct
`/releases/latest/download/<asset>` links as fallback. The release APK is signed with the repository's
open-source release keystore (`release/roadcopilot-release.jks`, documented in `release/README.md`)
and can be installed directly on Android.

## Main features (implemented)

- **Clean map-first OpenStreetMap navigation**: the main app screen is the clean full-screen MapLibre
  map (`Mapa` in the menu). With no route it shows a compact destination search bar (or long-press on
  the map). The menu separates `Mapa` (live close follow view) from `Rota completa` (full-route
  overview with alternatives, ranking and turn-by-turn itinerary) instead of placing tabs over the
  map. Active navigation shows position-dependent warnings in real time; by default the clean HUD
  keeps only remaining distance, speed limit, current speed and ETA, plus compact 2D/3D, compass
  (`Bússola`) and movement-aligned (`Movimento`) camera controls. Every map overlay can be customized
  in Settings → *Mapa — elementos sobrepostos* (17 options including maneuvers, destination, status,
  duration, next curve, next hazard, voice announcement, GPS/off-route, predictive intelligence,
  profile, Rally mode and camera controls), with clean-default/show-all/clear presets. Nominatim
  explicit search, OSRM and Valhalla providers, alternatives, avoid preferences, GPS tracking,
  authoritative versioned navigation snapshots with validated/adaptive GPS filtering, route-aware
  map matching (including parallel-road corridor alternatives and wrong-carriageway detection),
  geometry-reconciled route/maneuver offsets, maneuver lifecycle tracking, transactional rerouting
  with stale-result rejection, a centralized deduplicated/urgency-aware speech decision engine and
  single-utterance TTS playback (off-route detection and recalculation also work offline from
  downloaded graphs or the active/saved route's captured OSM corridor), and route snapshots for
  offline reuse. Navigation can start from the current GPS position: if that position
  is on the route it starts from the nearest point, otherwise the route is recalculated from the GPS
  position to the destination. In `Rota completa` the origin and destination of the planned/loaded
  route can be edited (place search or current GPS for the origin) and the route is recalculated.
  Route type **Caminhos de terra** (also triggered by Rally mode) prefers dirt tracks/unpaved roads:
  with offline rally packs/regions it uses those track-capable graphs; online without a rally pack
  it fetches a wide OSM corridor around the paved baseline with Overpass, builds a local graph with
  tracks and motor-accessible `path` trails, and reruns A* in dirt/rally mode, keeping the paved
  baseline as an explicit alternative. Bicycle-only paths are never routed by car.
- **Conduzir (drive) mode**: full-screen 3D map (high pitch/zoom) with selectable camera behaviour:
  **GPS** (locked to live GPS, heading-up), **Norte** (locked to live GPS, north-up) or **Livre**
  (free pan, pinch zoom, two-finger rotation and two-finger tilt; touching the map in a locked mode
  automatically unlocks it, and the GPS/Norte buttons re-lock and recentre). The vehicle marker is a
  procedurally generated low-poly 3D model (box/frustum/cylinder mesh with flat shading and
  perspective) with distinct models for car, van, truck, motorcycle, bicycle, e-bike and e-scooter;
  in free mode it stays anchored to the projected GPS position and rotates with the map.
  Warnings are condensed into traffic-sign symbols with minimal text: next curve sign with
  curve-strength segments, smaller next opposite-direction counter-curve sign, upcoming hazard
  signs (surface, descent, rocks, water, narrow road, railway, pedestrian), next maneuver arrow
  sign, speed-limit sign and current speed digits. Works during active navigation and as a live
  GPS map without an active route.
- **Pedestre (walking) mode**: full-screen heading-up 2D map focused on the live GPS position with a
  pedestrian marker, search bar/long-press for walking routes (forced `FOOT` routing profile — OSRM
  `foot` / Valhalla `pedestrian`, 5 km/h fallback speed; the profile is preserved for recalculation),
  a symbol HUD with the next pedestrian maneuver arrow, hazards, GPS/off-route alerts and remaining
  distance chip, plus quick symbol buttons to start walking navigation or open Rota completa.
- **HUD (windshield reflection) mode**: pure-black full-screen display with the entire HUD rendered
  horizontally mirrored so the reflection in the car windshield is readable. A custom Canvas map
  draws the captured OSM corridor roads around the vehicle in subtle grey, a black/grey road bed,
  the remaining route ahead in glowing cyan, the travelled part dimmed, the destination marker and
  the low-poly 3D vehicle/pedestrian marker. Supports the same **GPS** (heading-up), **Norte**
  (north-up) and **Livre** camera modes: in free mode the mirrored map can be panned, pinch-zoomed
  and two-finger rotated (gestures auto-unlock from a locked mode; GPS/Norte recentre and re-lock),
  with the 3D marker following its projected GPS position. Shows large current-speed digits,
  speed-limit disc, curve / counter-curve / hazard / maneuver / GPS warning symbols and remaining
  distance with minimal text, leaving most of the screen black for low stray light in the
  reflection. Contains subtle non-mirrored controls (menu, start/route and camera modes) so the
  phone remains controllable.
- **Bicycle mode, GPX and route manager**: select a bicycle, e-bike or e-scooter in the garage or set
  the bicycle routing profile; route planning switches to the bicycle profile, avoids motorways,
  adjusts avoid-unpaved to road vs mountain bikes (offline A* supports bicycle routing; runtime
  graphs include bicycle-accessible cycleways/paths/tracks). The `Rotas e GPX` section imports GPX
  tracks/routes (`trkpt`/`rtept`, optional elevation), saves the current planned/active route with an
  offline snapshot, loads saved routes into the map/route screen, starts navigation offline and
  exports GPX with elevation; routes can be deleted or exported from the manager. In GPX mode, when
  navigation starts off the trail (or the vehicle leaves it), the app calculates the shortest
  connector route to the nearest point on the GPX trail and then follows the remaining trail.
- **Vehicle garage and complete catalog**: search a built-in catalog of 249 models from 2000 onwards
  (127 cars, 35 vans, 22 trucks, 44 motorcycles, road/mountain/hybrid bicycles, e-bikes and
  e-scooters) with indicative gear ratios, torque curves, weights, consumption/energy values and
  chainring/cassette teeth; add, select, edit or delete user vehicles with custom properties. Trucks
  have their own vehicle type, filter and heavier average speed estimate. Room schema migrated to v5.
- **Vehicle selection and route types**: when planning/navigating in `Rota completa` choose the
  vehicle and route type: Recomendada, Mais curta, Menos subida (elevation gain), Estrada, Mais fácil,
  Menor consumo (vehicle energy model), Sem portagens, Sem autoestradas. Options are adapted per
  vehicle/profile (bicycles hide irrelevant tolls, mountain bikes allow trails unless "Estrada" is
  chosen), origin/destination can be searched directly, cargo load (kg) feeds the model, and changing
  vehicle/strategy replans the planned route.
- **Vehicle-aware gear advice**: without OBD RPM a vehicle-property model uses speed, terrain grade,
  cargo load, mass, gear ratios/final drive, wheel radius and torque curve to recommend gear
  up/down/hold or a target gear; with OBD active the existing RPM/load/curve logic is complemented
  with ratio-based gear inference. Bicycles/e-bikes recommend front chainring and rear sprocket by
  teeth ratios and road/mountain/hybrid cadence targets (showing cadence and development); e-scooters
  receive no-gear/energy advice.
- **All European languages (UI, voice, routing, search)**: Settings → *Idioma da aplicação* offers
  48 European languages and switches the interface immediately (asset dictionaries for 46 languages plus
  Portuguese reference and English fallback; 1,211 UI strings). Changing the language also aligns the
  active voice profile language, search language and provider locale tags; voice language chips list
  all European languages. Turn-by-turn/GPX instructions are localized for Portuguese, English, French,
  Spanish, Italian, German and Polish (English fallback otherwise), and all UI text goes through a
  runtime localizer including Material components and snackbars.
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
  and real Android TextToSpeech with language/voice availability checks. Spoken guidance is strictly
  **route-focused and movement-gated**: it only runs during active navigation and while the vehicle
  is actually moving (hysteresis + progress fallback), pauses/skips everything at standstill, and
  cuts the current utterance immediately when the vehicle stops; announcements are never marked
  delivered while parked. Turn-by-turn maneuvers are scheduled before hazards and curves so route
  instructions are not starved; gear advice, diagnostics, fuel warnings, generic intelligence
  summaries and road-memory chatter are visual/replay-only and never mixed into TTS. Announcements
  are paced in real time: at most one new request per vehicle update, one speech at a time, stale
  targets behind the vehicle are discarded/skipped, and a short pause separates utterances.
- **Vehicle telemetry and diagnostics**: ELM327 protocol, Classic SPP + BLE GATT transports, 33 Mode 01
  PIDs, supported-PID discovery, unsupported/invalid/stale/disconnected states, speed-source manager
  (OBD vs GPS with explicit fallback and discrepancy), fuel estimates, DTC read/clear (explicit
  confirmation), readiness monitors, bilingual DTC knowledge base, health monitor, per-vehicle
  profiles, maintenance notes.
- **Gear shift advisor**: vehicle-specific RPM plans, predicted RPM from gear ratios, overspeed
  rejection, uphill/downhill/engine braking/curve-aware advice, automatic/CVT advice, EV/hybrid
  no-shift energy advice, hysteresis/cooldown, visual recommendations/dashboard widget and optional
  gear voice settings (TTS output is reserved for route guidance).
- **Driving profiles**: Smooth, Defensive, Normal, Dynamic and custom profiles; central profile engine
  feeding copilot, gear advisor, analytics, routing preferences and dashboard; safe bounds; profile
  history per trip and comparison analytics with sample-size caveats.
- **Trip analytics**: trip recording, driving events, curve analytics (entry/exit/min speed, lateral
  acceleration, braking before entry, warning delivered), trip reports, schematic track map, speed
  distribution, comparison with previous trip.
- **Offline recalculation**: when the vehicle leaves the active route, the navigation session tries
  downloaded regional graphs and the European/national compact graph first, then falls back to a
  local graph built from the active or saved route's captured OSM corridor (around the route) so it
  can route back to the destination without Internet if the new position snaps to those roads. Off-route
  hysteresis also uses observed position displacement when the location provider omits speed.
- **Offline**: downloadable regions (bbox, searched place, route corridor) with real OSM road network,
  routing graph (A* on-device with restrictions, one-way, access, alternatives) and optional MapLibre
  vector tile packs (OpenFreeMap terms enforced: ≤3,000 tiles / 50 MB per download, offline only where
  the source permits it), WorkManager queue with pause/resume/cancel/retry/update/delete, SHA-256
  integrity, freshness warnings, saved route snapshots with local re-analysis.
- **European offline map packs (choose your maps)**: *Mapas offline* lists 53 Geofabrik Europe
  extracts (countries plus Azores, Alps, DACH and Britain–Ireland aggregates) with accent-insensitive
  search, installed filtering and per-map download/update/cancel/delete. Each self-contained pack
  (`tools/build_national_pack.py`) carries a compact CSR graph of the classified road network,
  optional route-analysis cells and an own embedded vector basemap (Natural Earth outline selected by
  actual feature geometry + roads, including local/unclassified/service/track classes when present),
  without Overpass/OpenFreeMap per-download limits. Several countries can be installed simultaneously;
  offline routing and the local basemap automatically select the pack covering the current
  position/route. Portugal's standard pack is served from the latest release; standard
  (`pack-<slug>.zip`) and rally (`rally-<slug>.zip`) packs for Andorra, Monaco, Liechtenstein, Malta,
  Luxembourg, Faroe Islands, Isle of Man and Guernsey–Jersey are published to the `maps-europe`
  release, and the same workflow builds other European countries on demand. Street-level OSM tags remain available through regions and
  route corridors.
- **Automatic current-region download**: opt-in setting in *Mapas offline* (also in Settings →
  Navegação e encaminhamento) that watches the current location while the app process is running and
  automatically queues an offline region around it (configurable 1–15 km radius, road data and vector
  map pack when the tile source permits) only when validated Internet is available (Wi-Fi or mobile
  data) and online services are enabled. It never duplicates an existing region whose bounds cover
  the position, requires location permission, delegates the download to WorkManager and is
  throttled/cooldown-protected to avoid repeated attempts; status is shown in *Mapas offline*.
- **Caminhos de terra / Rally mode**: the route type **Caminhos de terra** in `Rota completa`/Settings
  (and the persistent **Rally mode** setting with badge and safety disclaimer on Navigation) makes
  the car A* routers in `OfflineRouter`/`CompactNationalRouter` prefer dirt/unpaved tracks: unpaved/
  track edges keep normal travel time while paved roads are penalised (motorway/trunk ×8,
  primary/secondary/links ×5, tertiary ×3.5, local paved ×2.5), `avoidUnpaved` is ignored,
  route-ranking recommendation is skipped, and the choice is stored in offline route snapshots.
  Rally packs built with `--include-tracks` add local/service/track roads to the compact graph and
  basemap; regions/corridors already include tracks. When a dirt route is requested online without a
  track-capable offline graph, the app queries Overpass for a wider OSM corridor around the route,
  builds a local graph (tracks, unpaved roads and `path` ways explicitly open to motor vehicles) and
  reroutes in rally mode, keeping the paved baseline as an alternative. Standard offline packs are
  detected as lacking tracks, so they no longer silently override a dirt request while online; without
  Internet the user is told to download a rally pack. Very long dirt routes (>~22 km) online need a
  rally offline pack because the Overpass corridor is capped; bicycle-only paths remain forbidden to
  cars.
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
  capped at 1,500 km²; tile updates replace data rather than applying deltas. Standard European
  national packs cover the classified road network (motorways, trunk, primary, secondary, tertiary
  and links), not residential/service/track streets; rally packs built with `--include-tracks` add
  those streets/tracks at a much larger size, and their offline analysis remains geometry-based
  (mapped OSM hazard tags/speed limits come from downloaded region/corridor data). Packs require
  loading the compact graph into memory for offline routing and use `largeHeap`; rally packs for
  large countries can be very large. Additional European packs must be generated by the workflow (or
  a local run of `tools/build_national_pack.py`) and hosted at the configured base URL; routing
  across borders between separate country packs is not supported automatically. Rally mode only
  expresses a preference for dirt roads and never guarantees track condition or legality.
  Automatic current-region monitoring runs while the app process is alive (downloads continue via
  WorkManager); it skips positions already covered by a region (including failed or cancelled ones,
  which can be retried/deleted manually) and cannot download while Internet is unavailable.
- Manufacturer-specific OBD parameters (TPMS, transmission temperature, true gear, oil pressure,
  battery SoC, EV data) are not decoded unless exposed through a validated extension; generic OBD-II
  does not provide them and the app shows them as unavailable.
- In-progress trips are persisted at finish only; GPS accuracy is not yet displayed; release build is
  signed and unminified.
- Planned-route ranking uses geometry-only local analysis until full corridor/elevation analysis occurs
  at navigation start; predictive diagnostic trends are in-memory during drives (DTC risks and vehicle
  calibration persist); excluding a past trip rebuilds behaviour learning but does not retroactively
  remove road-memory entries; SIMULATOR gear/RPM values are approximate when ratios are unconfigured;
  weather is current+hourly forecast from Open-Meteo plus local cache history (no weather archive).
