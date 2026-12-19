# Road Copilot — Implementation Progress

Last updated: 19 December 2026

This is the living record of what was actually implemented, verified and what remains. It is
deliberately conservative: a feature is only marked complete when real code exists and was compiled;
"verified" additionally requires an executed test or build check.

## Verification summary (this environment)

| Check | Result |
|---|---|
| Repository inspection | Empty directory before start (no existing code). Clean multi-module project created. |
| Toolchain | JDK 21 (`/home/hdlrocha/.jdks/jdk-21.0.13.1+2`), Android SDK Platform 35, build-tools 35.0.0, Gradle 8.10.2 wrapper, AGP 8.8.1, Kotlin 2.1.0. |
| `gradle test` (all JVM + Android local unit tests) | **BUILD SUCCESSFUL — 318 unique tests, 0 failures, 0 skipped** (45 test classes; measured from XML reports, including the navigation/copilot overhaul suites). |
| `gradle :app:assembleDebug` | **BUILD SUCCESSFUL** — `app/build/outputs/apk/debug/app-debug.apk` (70 MB). |
| `gradle :app:assembleRelease` | **BUILD SUCCESSFUL** — `app/build/outputs/apk/release/app-release.apk` (62 MB, signed with `release/roadcopilot-release.jks`, minification disabled). |
| APK manifest check (`aapt dump xmltree`) | `LocalActivity`, `NavigationService` (foregroundServiceType=location), `RoadCopilotCarAppService` with `androidx.car.app.CarAppService` + category `androidx.car.app.category.NAVIGATION`, application metadata `androidx.car.app.minCarApiLevel=1`, permissions `NAVIGATION_TEMPLATES`, `ACCESS_SURFACE`, location, foreground service, Bluetooth verified. |
| LaTeX documentation | 21 documents compile with `pdflatex` (0 errors), including `ADVANCED_INTELLIGENCE.tex` and the three navigation/copilot audit, architecture and validation reports. |
| Emulator run | **Performed manually on Android 15 (API 35) x86_64 emulator**: all 9 drawer sections, Inteligência tabs/actions, route search + OSRM planning, simulated navigation arrival, trip report + 3D replay, learning/calibration/memory persistence, mock OBD connect/read, saved offline route start, settings/theme toggles. 4 runtime bugs found and fixed (MapLibre init crash, main-thread HTTP, arrival finalisation self-cancel, safety-notice cold-start race). No automated instrumented/Compose test suite or real hardware run. |
| Real OBD adapter / vehicle | **Not performed** (no hardware). |
| Android Auto / Desktop Head Unit | **Performed manually on Android 15 (API 35) emulator with Android Auto 18.0.664264 and Desktop Head Unit 2.0**: Road Copilot listed and launched from the Android Auto launcher, NavigationTemplate inactive/compact/full surfaces, navigation started from a saved route (host ETA card, route/vehicle/curve/hazard rendering, live updates), arrival finalisation, and host-initiated stop (`onStopNavigation`, NavigationService stopped, trip persisted). 2 Android Auto defects found and fixed (minCarApiLevel metadata location; surface text clipping/overlap). Real head unit not tested. |
| Live network providers | Nominatim search, OSRM routing, OpenFreeMap map tiles/style and Open-Meteo weather refresh exercised live on the emulator; remaining providers tested with fixtures/fake HTTP client. |
| Portugal / European national offline packs | **Implemented and verified on Android 15 (API 35) emulator**: `tools/build_national_pack.py` generalized for all 53 Geofabrik Europe entries (countries + Azores/Alps/DACH/Britain–Ireland), generic Natural Earth selection by actual feature geometry, `includesTracks` rally packs and catalog-driven URLs. Portugal v1.0.4 stats retained (219,399 classified road ways, 2,339,673 nodes, 4,082,395 directed edges, 16,898 restrictions, 103.1 MiB graph, ~54 MB zip). Emulator: catalog search/filter, Andorra rally pack download from local HTTP server (`rally-andorra.zip`), coexistence with Portugal, local basemap rendering with track/paved classes, stale-GPS focus and offline route planning/active navigation with Rally mode. |
| European maps / Rally mode | **Implemented and unit-tested**: 53-entry `EuropePackCatalog` with accent-insensitive search, standard/rally URLs and configurable base URL; multi-map `NationalPackManager` and routing/basemap pack selection; Rally mode weighting in both offline routers (unpaved/track ×1 vs paved motorway/trunk ×8, primary/secondary ×5, tertiary ×3.5, local ×2.5), snapshot persistence, UI badge/caution and Settings switch. Differential dirt-vs-paved route selection verified by unit tests in `OfflineRouterTest` and `CompactNationalGraphTest`; emulator UI download + rally route planning verified. |
| Automatic current-region download | **Implemented and emulator verified**: opt-in `autoDownloadCurrentRegion` setting (and 1–15 km radius), `CurrentRegionAutoDownloader` monitors settings/connectivity/location while the app process is alive, checks validated Internet and location permission, skips existing covering regions, delegates to `OfflineRegionManager.createRegion`/WorkManager; status shown in UI. Unit tests cover policy/request coverage; emulator showed waiting status with Wi-Fi/data off and automatic creation of `Região automática 38.722, -9.139` after Wi-Fi became validated. |
| GitHub Releases / APKs | Published by `.github/workflows/android-release.yml` on tag push: v1.0.0 initial release; v1.0.1 configurable AI/hero release; v1.0.2 emulator-found crash and persistence fixes; v1.0.3 Android Auto fixes; v1.0.4 Portugal national pack; v1.1.0 European map selection and Rally mode; v1.1.1 automatic current-region download; v1.1.2 Navigation screen crash hardening; v1.1.3 real-time TTS pacing; v1.1.4 offline recalculation on off-route deviation; v1.1.5 map-first navigation UI with full-route tab; v1.1.6 clean map screen, menu-based `Mapa`/`Rota completa` sections and customizable map overlays; v1.2.0 bicycle mode, GPX/route manager, vehicle garage/catalog, vehicle selection and vehicle-aware gear/route options; v1.3.0 full European language support; v1.3.1 release-only publishing; v1.3.2 current release with named APK assets (`RoadCopilot-vX.Y.Z.apk`, `RoadCopilot-latest.apk`, `portugal-national-pack.zip`, SHA256SUMS.txt) and all historical releases normalized; `.github/workflows/europe-maps.yml` builds additional standard/rally country packs to the `maps-europe` release on demand. |

## Phases

### Phase 0 — Repository inspection and specification — COMPLETE (documentation verified)
- Inspected empty repository and environment; researched current Android for Cars App Library
  navigation requirements (NavigationTemplate, NavigationManager, permissions), OSM tile policy,
  Nominatim policy, OSRM/Valhalla demo constraints, OpenFreeMap offline terms (≤3,000 tiles / 50 MB,
  ≤4 parallel requests, identifying User-Agent).
- Wrote `docs/ROAD_COPILOT_SPECIFICATION.tex` (v1.0 + extended scope sections for offline maps, gear
  advisor, driving profiles) and 16 subsystem documents; all compile to PDF.

### Phase 1 — Android foundation — COMPLETE (build verified; UI not instrumented)
- 26 Gradle modules, version catalog, wrapper (`gradlew`).
- Compose Material 3 design system with light/dark/high-contrast night themes, speed gauge, tiles,
  badges (`design-system`).
- Hilt in `app` (`AppModule`, `RoadCopilotApp`), 8-section drawer UI (Navegação, Painel, Road Copilot,
  Veículo, Viagens, Saúde, Mapas offline, Definições), safety notice dialog.
- Room database version 3 with 23 entities, real `MIGRATION_1_2` (adds `trips.notes`) and
  `MIGRATION_2_3` (new tables/columns for profiles, gear, offline tasks, extended trips/telemetry).
- DataStore settings repository with configurable endpoints, tile sources, units, vehicle, dashboard,
  retention, developer/simulation flags; sanitization disables simulation when developer mode is off.

### Phase 2 — Mapping and navigation — IMPLEMENTED (unit tests + build verified; live UI/device not run)
- MapLibre Native 11.13.5 map in the phone Navigation screen: configurable style URL (OpenFreeMap
  default), route line, curve/hazard debug overlays, destination and vehicle markers, camera follow,
  long-press destination selection, attribution retained.
- Nominatim explicit search (no autocomplete, rate-limited 1.1 s, caching absent), OSRM and Valhalla
  providers with localization, alternatives, avoid flags (OSRM `exclude` fallback reported honestly).
- `MapMatcher` (accuracy/heading/continuity cost, window, off-route hysteresis, dead reckoning) and
  `RouteTracker` (maneuvers, road names, arrival) — 8 tests.
- Route planning (offline-first when graphs exist, online/offline fallback), route recalculation on
  deviation, route preview with alternatives, route snapshot storage, foreground `NavigationService`.
- Permission prompts for location/notifications (dashboard/navigation) and Bluetooth (settings).

### Phase 3 — Road geometry engine — COMPLETE (unit tested)
- `core:geo`: geodesy, tangent plane, resampling, Savitzky–Golay smoothing, spatial grid, tile math,
  corridor helpers, location fix model.
- `curve-analysis`: curvature (heading derivative + Menger cross-check), segmentation, five
  categories, boundary/context modifiers, shapes (hairpin, tightening, opening, compound), sequences
  and relationships. 21 tests.

### Phase 4 — Hazard analysis — COMPLETE (unit tested)
- `hazard-analysis`: OSM tag attributes/hazards (ways + nodes), geometry hazards, elevation profile
  analysis (gradient, steep, abrupt, mountain, descent-before-sharp-curve), dedup with provenance.
- `road-analysis`: corridor matching with spatial index and parallel-road rejection, curve context
  re-evaluation, hazard offsets, maneuvers, data quality, SHA-256 analysis cache. 5 tests.

### Phase 5 — Predictive voice copilot — COMPLETE (unit/integration tested; Android TTS not device-tested)
- `driving-copilot`: dynamic lead distances, 5-category stage plans for MINIMAL/NORMAL/DETAILED,
  catch-up guarantee, jitter-safe dedup, sequence summary/sentences/completion, hazard batching and
  merging, interval wording, repeat, priority queue with obsolete pruning and generation purge,
  maneuver announcements, gear/external enqueue, snapshot. PT-PT and English messages.
- `tts`: Android TextToSpeech speaker with language/voice selection, speech rate, audio focus,
  interruption/timeout handling, language availability reporting; `core:audio` focus manager.
- `AppContainer` speech loop logs every utterance (SPOKEN / SUPPRESSED / INTERRUPTED / FAILED) and
  respects global voice mute while still generating announcements.
- Mandatory acceptance test `everyCurveOnSimulatedRouteIsAnnouncedForEveryBuiltInProfile` passes for
  all four built-in profiles; real-route integration test in `OfflineJourneyIntegrationTest`.

### Phase 6 — OBD, telemetry — COMPLETE at protocol/unit level (hardware not tested)
- `core:vehicle`: 33 Mode 01 PIDs with validation, supported-PID bitmasks, ELM327 parser (CAN,
  ISO-TP multi-frame, legacy, errors), client with timeouts/retries, DTC codec, monitor status,
  DTC knowledge base (24 bilingual codes + generic fallback), units/fuel, speed source manager,
  polling scheduler. 19 tests.
- `obd`: Bluetooth Classic SPP, BLE GATT auto-discovery transport, device discovery, real gateway
  with init/discovery/polling/unsupported marking/reconnect backoff, mock gateway (speed, 6-speed
  model, telemetry, mock DTCs) clearly flagged SIMULATION.
- `telemetry`: repository merging samples, staleness, disconnect handling, speed source state,
  derived consumption/average/range/accelerations (estimated), batched Room persistence.
- Fuel/dynamics/units integrated in Vehicle dashboard tabs.

### Phase 7 — Vehicle dashboard — IMPLEMENTED (build verified; UI not instrumented)
- Driving tab with speed/limit, coolant, oil, load, throttle, gear, battery, fuel, consumption,
  range, trip distance/time, gear advisor widget; Engine tab; Fuel tab with price/unit explanation;
  Performance tab; Tires tab with explicit "not available via generic OBD-II" messaging.
- Configurable dashboard widget order on the main dashboard (settings string + fallback merge of
  speed/limit).
- **Known gap:** GPS accuracy tile shows "—" because accuracy is not carried in telemetry/UI state.

### Phase 8 — Vehicle health and diagnostics — COMPLETE (monitor unit tested; DB flows not instrumented)
- `vehicle-health`: `HealthMonitor` (sustained readings, hysteresis, non-definitive wording, estimate
  rejection, voltage/oil/coolant/trim/load rules), `VehicleHealthManager` (diagnostics sessions,
  codes history, explanations, confirmed clearing, alerts, maintenance notes, connection history,
  urgent alert stream to voice). 3 tests.
- UI: DTC cards with expandable explanations, readiness monitors, sessions, code history, health
  alerts, maintenance notes, vehicle/profile editor with validation, OBD connect/disconnect and
  diagnostics.
- **Known gaps:** per-vehicle threshold overrides exist in the schema (`thresholdsJson`) but are not
  editable in UI; maintenance notes list is not displayed (only added/stored).

### Phase 9 — Driving analytics — COMPLETE (unit tested; persistence flows not instrumented)
- `trip-analytics`: event detector (normal vs harsh braking/acceleration, informational cornering,
  sustained overspeed, high load, high coolant), curve analytics (entry/exit/min speed, lateral
  acceleration, braking before entry, acceleration after exit, duration, warning delivered),
  `TripRecorder` (distance from positions or speed, moving time, speed distribution, fuel from fuel
  rate, elevation gain/loss with 0.5 m gate, RPM/high-RPM time, gear changes, recommendations,
  profile segments, simplified track), reports, JSON/CSV export, profile comparison with sample-size
  caveats. 6 tests.
- UI: trips list, detail report, schematic track map, speed distribution bars, curve records, event
  list, comparison with previous trip, profile comparison table with caveats.
- **Known gaps:** in-progress trips are persisted only at finish (process death loses the active trip);
  trip retention cleanup and events-from-live navigation counters are not scheduled/displayed live
  beyond the trip report; export UI exports a summary JSON of trips (full per-event export helpers
  exist in `TripExporter` for reports).

### Phase 10 — Android Auto — IMPLEMENTED and DHU-verified (real head unit not tested)
- `android-auto` with Car App Library 1.7.0 (`app` + `app-projected`): `RoadCopilotCarAppService`,
  session, `RoadCopilotNavigationScreen` using `NavigationTemplate`, `SurfaceCallback` drawing,
  `NavigationManager` navigationStarted/Ended/updateTrip, `NavigationManagerCallback.onStopNavigation`,
  in-context `Alert` for approaching high-severity hazards, `CarNavigationBridge` state.
- `NavSurfaceRenderer`: schematic map from real route geometry, curve/hazard/destination/vehicle
  markers, speed with source, limit, instruction, next curve/hazard, ETA/profile, attribution,
  dark/light handling, visible-area insets. Unit tests for projection geometry and bridge.
- **Known gaps:** schematic canvas instead of tiles; vehicle data on car limited (no RPM/coolant/fuel
  widgets); `HostValidator.ALLOW_ALL_HOSTS_VALIDATOR` for development (must be restricted for Play);
  Desktop Head Unit run verified; real head-unit/vehicle run outstanding.

### Phase 11 — Offline operation — IMPLEMENTED (routing/codec unit tested; live downloads/packs not run)
- `offline-router`: OSM corridor → car graph builder (filtering, speeds, oneway, roundabout, access,
  POIs, turn restrictions), A* router with state (node, incoming way), alternatives, snapping,
  localized instructions, graph merging, binary codec with magic/version/SHA-256. 9 tests.
- `offline-maps`: `TileSource` policy model (OpenFreeMap limits enforced; custom raster opt-in;
  OSM tile servers never used), `OfflineRegionManager` (planning, tile/road size estimates, storage
  check, duplicate prevention, create/pause/resume/cancel/retry/update/delete, auto-update enqueue,
  outdated check), `OfflineEngine` + `OfflineRegionWorker` (WorkManager) pipeline: Overpass
  bbox/corridor download → gzip JSON atomic write → graph build + checksum verify → optional
  MapLibre offline pack with byte/tile budget → finalisation, 3 tests (codec, policy, helpers).
- Saved route snapshots: geometry, steps, OSM corridor, elevation → local re-analysis and offline
  navigation; offline corridor repository feeds analysis for offline-calculated routes. Offline
  journey integration test passes.
- **Known gaps / limitations:** no offline elevation for new offline routes; offline routing is car
  only, single destination, no waypoints; rectangle road regions limited to 1,500 km² (whole-country
  downloads via Overpass remain impractical; see Phase 16 national pack built from Geofabrik extract);
  no true incremental tile updates (update replaces data); MapLibre pack downloader and Overpass
  bbox/around downloads not exercised against live services.

### Phase 12 — Final optimization and release — PARTIAL
- Debug and release (unsigned, unminified) builds succeed; tests pass; documentation written.
- Debug APK ~70 MB, release ~62 MB. R8/resource shrinking disabled; ABI splits not done.
- No CPU/memory/battery profiling, baseline profiles, long-duration driving sessions, or lifecycle
  stress tests were run. Real hardware validation is outstanding (see below).

### Phase 13 — Advanced intelligence layer (11 systems) — IMPLEMENTED (unit tests + builds verified; UI/device not run)
- New pure-JVM Gradle module `:intelligence` (no Android dependency) implementing: `ConfidenceEngine`,
  `PredictiveRoadIntelligence`, `EnvironmentalHazardEngine`, `PredictiveContextEngine`,
  `DriverBehaviourLearning`, `VehicleLearning`, `PredictiveDiagnosticsEngine`, `IntelligentRoutePlanner`,
  `RoadIntelligenceMemory`, `ReplayRecorder`/`ReplayPlaybackController`/`ReplayCodec` and
  `CoDriverSimulatorEngine`; 23 new tests in 3 test classes pass.
- `core:network`: `OpenMeteoWeatherProvider` (keyless, configurable endpoint, defensive JSON parser,
  deterministic warnings), `weatherBaseUrl` endpoint; 4 new parser/fixture tests pass.
- `gear-advisor`: optional learned-hint provider blends a safe-clamped adaptive upshift point into
  `GearShiftAdvisor.planFor` only when no explicit user RPM band is set; 3 new tests pass (28 total).
- Room schema v4: new entities `driver_learning`, `trip_learning_contributions`,
  `vehicle_calibrations`, `weather_cache`, `road_memory_features`, `road_memory_segments`,
  `trip_replays`, `trip_replay_frames`, `predictive_risks`; `trips.excludedFromLearning`;
  `IntelligenceDao`; explicit `MIGRATION_3_4`; version 4.
- Settings: `learningEnabled`, `weatherEnabled`, `weatherBaseUrl`, `weatherCacheMinutes` with UI in
  Settings and weather-cache history in the intelligence screen.
- App: `WeatherRepository` (Room cache, freshness/staleness/offline fallback, retry backoff),
  `IntelligenceManager` (engines, persistence, learning contributions/rebuild, calibration, memory,
  risks, weather, replay, simulator), `AppContainer` wiring, per-tick integration in
  `NavigationSessionManager` (predictive look-ahead/context/confidence, environmental hazards,
  memory suggestions, replay frames/markers, learning tick, vehicle calibration, diagnostics,
  auditioned voice via `CopilotEngine.enqueueExternal`, trip-finish learning contribution/replay/memory/
  calibration/risk finalisation), route ranking in `planRoute`, 3D replay + exclude toggle in Trips,
  route scores/live predictions in Navigation, new drawer section `Inteligência` with six tabs.
- `docs/ADVANCED_INTELLIGENCE.tex` documents scope, algorithms, data model, integration, tests and
  limitations; README/status/testing docs updated. User request was truncated after the title of
  section 4; systems 4–11 were implemented from their listed titles with documented assumptions.
- Not verified automatically: Compose UI interaction/rendering, Room migration 3→4 execution, live
  Open-Meteo calls, long-trip performance, TTS with new optional announcements, hardware.

## Extended scope status

### Offline map manager (spec 31) — implemented as above with limitations
Region selection by radius, searched place or route corridor; plan preview (tiles, zoom reduction,
estimated size, storage, warnings); download queue with WorkManager; pause/resume/cancel/retry;
update; delete; integrity verification; freshness (90 days); duplicate prevention; auto-update
enqueue; POIs; routing graph; corridor packages; offline analysis and routing; clear UI badges for
missing online data. Not implemented: whole-country/single-country packages beyond area cap,
pre-downloaded elevation grids, true delta updates, offline base map for arbitrary regions without
a downloaded pack.

### Gear shift advisor (spec 32) — implemented (25 tests)
Vehicle-specific operating plan, torque/ratio predictions, overspeed rejection (88% max RPM ceiling,
1.7× conservative bound when ratios unknown), uphill/downhill/engine-braking/curve logic, automatic/
CVT advice, DCT sequential, EV/hybrid no-shift advice, plausibility checks, persistence/cooldown,
voice output, dashboard widget, recommendation and shift-event persistence. Not implemented:
manufacturer-specific shift maps/torque databases, user editing of torque curve points in UI
(schema supports it), CVT-specific ratio modelling.

### Driving profiles (spec 33–36) — implemented (7 profile tests + copilot integration tests)
Built-ins Smooth/Defensive/Normal/Dynamic, custom profiles (create by duplicate, rename via save,
reset, delete; built-ins protected), sanitizer bounds, central engine resolving copilot policy,
persistence in Room + active id in DataStore, switching during navigation without losing progress or
repeating delivered announcements, profile segments in trips, profile comparison analytics with
sample-size caveats, settings UI sliders. Not implemented: profile switching from Android Auto
templates, profile-specific curve segmentation parameter changes (only lead/timing/phrasing,
hazard categories, gear, analytics, route prefs and dashboard settings are parameterized).

### Additional data models & migrations (spec 37) — implemented
`offline_download_tasks`, `driving_profiles`, `gear_recommendations`, `gear_shift_events`,
`trip_profile_segments`, extended `trips`/`telemetry_samples`/`trip_events`, migration 2→3 SQL and
migration 1→2 in `RoadCopilotDatabase.MIGRATIONS`. Migration SQL was not executed in a Room
migration test (no instrumentation run).

### Advanced intelligence systems (spec 38) — implemented (30 new tests)
Predictive road look-ahead/scenario recommendations; personalised behaviour learning with export/
reset/exclude; weather + environmental hazards with cache/staleness/offline geometric analysis;
predictive vehicle diagnostics; intelligent route scoring/recommendation; local road memory; 3D trip
recording/replay with Compose player; vehicle learning & confirmed calibration; confidence engine;
predictive context engine; co-driver simulator using the real CopilotEngine. See
`ADVANCED_INTELLIGENCE.tex` for algorithms, data model and limitations. Not verified: on-device UI,
Room v4 migration, live weather calls, long-trip performance, hardware.

### Phase 14 — Emulator verification and crash fixes — COMPLETE (manual emulator smoke test)
- Emulated the app on a Pixel 6 API 35 x86_64 AVD (720x1600, Android 15) and exercised every drawer
  menu, Inteligência tabs and actions, Vehicle tabs, Health actions (mock OBD connect/read/clear dialog,
  maintenance note, vehicle editor save), Offline modes/saved routes/update check, Copilot voice test,
  Settings toggles/theme/duplicate-profile dialog, live Nominatim + OSRM route planning, simulated
  navigation to arrival, trip detail, 3D replay playback, learning export, calibration proposal,
  memory list/dismiss, and co-driver simulator.
- Fixed runtime bugs found during emulation:
  1. `NavigationScreen` crashed on open because `MapLibre.getInstance(context)` was never called
     (`MapLibreConfigurationException`); now initialised in `RoadCopilotApp.onCreate`.
  2. `OkHttpJsonClient.execute` blocked on the caller's main dispatcher, causing
     `NetworkOnMainThreadException` in search/route/weather flows ("Falha na pesquisa"); moved to
     `Dispatchers.IO`.
  3. Arrival finalisation cancelled its own `finishingJob` in `stopNavigationInternal`, so suspending
     DB writes were cancelled and 3D replay, aggregated driver learning and road memory were silently
     lost; fixed self-cancellation condition and added error logging for persistence failures.
  4. Safety notice could reappear on cold start because its saveable state captured the initial default
     `AppSettings` before DataStore emitted; now derived from persisted settings.
  5. Inteligência action rows that were clipped off-screen on narrow devices now stack vertically so
     reset/clear controls are reachable.
- All 196 unit tests still pass; debug and release builds succeed.

### Phase 15 — Android Auto emulator / Desktop Head Unit verification — COMPLETE (manual DHU run)
- Emulated an Android Auto head unit with Desktop Head Unit 2.0 (1280x720, ADB tunneling over port
  5277) connected to Android Auto 18.0.664264 on the Android 15 (API 35) x86_64 test AVD. Because the
  `google_apis` image only ships the Android Auto stub, Android Auto was installed as a privileged
  system app on the test AVD (with the stock privileged-permission allowlist augmented for its missing
  privileged permissions) to reproduce a production-like host.
- Verified end-to-end: Road Copilot appears in the Android Auto app launcher as a navigation app;
  opens into the host map pane (compact) and full screen with the inactive `NavigationTemplate`
  surface; starting the saved Lisboa offline route on the phone switches the car to the active
  navigation surface and host ETA/destination card; route geometry, progress/vehicle marker, curve and
  hazard markers, speed/source, limit, ellipsized instruction, curve/hazard lines, footer and
  attribution render and refresh; arrival finalised and persisted the trip and returned the car UI to
  inactive; tapping the host stop/exit control invoked `NavigationManagerCallback.onStopNavigation`,
  stopped `NavigationService` and persisted the trip with note "Navegação terminada pelo utilizador".
- Defects found and fixed:
  1. `androidx.car.app.minCarApiLevel` metadata was declared on the `RoadCopilotCarAppService`
     `<service>` element. Car App Library 1.7.0 reads it from `<application>` metadata
     (`AppInfo.retrieveMinCarAppApiLevel`), so Android Auto showed "Road Copilot has encountered an
     unexpected error" on launch. Moved the metadata to `<application>`.
  2. `NavSurfaceRenderer` drew unbounded text: on the 410dp compact pane the inactive description
     was clipped, and on active navigation long instructions overlapped the limit/source text and ran
     off the panel. Added measured ellipsis fitting for every line, word-wrapped inactive text,
     right-aligned limit/attribution, and proportional row placement.
- Limitations: in-context hazard `Alert` was not triggered by the tested route (no high/critical hazard
  within 450 m); real car head unit, touch/rotary head-unit variants and Play host-validator rules are
  still untested. Reinstalling the APK while an Android Auto session is bound can trigger a Car App
  Library EGL surface abort/ANR until the host session is restarted (development-only hot reinstall).

### Phase 16 — Whole-Portugal national offline pack — COMPLETE (emulator verified)
- Added `tools/build_national_pack.py` to generate a self-contained country pack from the official
  Geofabrik extract (`portugal-latest.osm.pbf`): classified national/regional road network
  (motorway/trunk/primary/secondary/tertiary + links, mainland Portugal + Azores/Madeira) into a
  compact CSR binary graph (`graph.rcn`, v1): 219,399 ways, 2,339,673 nodes, 4,082,395 directed edges,
  16,898 turn restrictions, 103.1 MiB; interning of names/ways, microdegree coordinates, fixed
  19-byte edge records and trailing SHA-256. Optional gzip-JSON OsmCorridor cells (`--with-corridor`)
  remain available for offline mapped-tag analysis but are not included in the default pack.
- Added an own embedded vector basemap (`basemap/style.json`, 11.0 MiB): Natural Earth country outlines
  plus simplified classified roads grouped as MultiLineString features by class (no MapLibre tile
  provider/limits and no external layer files). Pack ZIP is ~54 MB compressed / ~120 MB installed.
- App support: `NationalPackManifest`/`NationalCorridorIndex` parsing + path validation;
  `NationalPackManager`/`NationalPackWorker` (WorkManager download with Range resume, progress, SHA-256
  verification, zip-slip protection, atomic install/update, cancel/delete, persisted as an
  `OfflineRegionEntity` with `regionType=NATIONAL`); offline UI card and region actions; configurable
  package URL in Settings (default: latest GitHub Release asset); local-network cleartext allowed only
  for localhost/127.0.0.1/10.0.2.2 via network security config; `SettingsScreen.Field` keeps a local
  draft while editing so fast typing no longer drops characters against async DataStore updates.
- Runtime: `CompactNationalGraph`/`CompactNationalRouter` (memory-compact arrays + A* with the same
  restrictions/alternatives/preferences/instructions semantics as `OfflineRouter`), selected by
  `OfflineRoutingProvider` when a national region is installed and loaded/routed on
  `Dispatchers.Default`; `NavigationScreen` automatically uses the local style when the default
  OpenFreeMap style URL is configured, with camera focus on mainland Portugal; route analysis for
  national routes is geometry-based offline (no Overpass fallback) to avoid huge corridor memory use;
  `largeHeap` enabled. Unit tests added: compact graph codec/router/restrictions/corruption and manifest/
  corridor index/path-safety (`204` unique tests, `29` classes).
- Verified on the Android 15 (API 35) x86_64 emulator: installed pack via UI download (~2 s from local
  HTTP server) and update flow; local basemap renders offline with PSS ≈400 MB (improved from ~930 MB
  when GeoJSON was parsed into Java objects); offline route Lisbon→Porto 310.8 km / 2 h 43 min plus
  317.9 km alternative, 549 maneuvers; starting navigation reaches active state in ~4.4 s with
  geometry-based curves/hazards; with Wi-Fi and mobile data disabled the local map still renders and a
  3.0 km / 2.9 km local route is planned with the offline graph. Release workflow now also builds and
  attaches `portugal-national-pack.zip` to tagged releases.
- Limitations: national routing covers the classified road network only (not residential/service/track
  streets, which remain available through region/corridor downloads); basemap has no labels/POIs/water
  polygons beyond the land outline; mapped OSM hazard tags/speed limits are not included in the
  default national pack (geometry-only analysis); pack updates require a full re-download/re-generation;
  release CI pack build takes several minutes.

### Phase 17 — European map selection and Rally mode — COMPLETE (unit tests + build + partial emulator verification)
- Generalised `tools/build_national_pack.py` from Portugal-only to any Geofabrik Europe extract: generic
  graph region/source labels, configurable `--source-url`/`--source-label`/`--focus-box`, canonical
  Geofabrik paths, `--include-tracks` for local/service/track classes (rally packs), generic embedded
  basemap with Natural Earth features selected by actual vertices (prevents overseas/antimeridian
  bbox false positives), road colours for local/track classes, generic corridor source label, and
  `includesTracks` in `manifest.json`.
- Added `tools/europe_regions.json` (53 entries: European countries/territories plus Azores, Alps,
  DACH, Britain–Ireland) and generated `EuropePackCatalog` with accent-insensitive search, region/slug
  lookup, standard/rally asset names and URLs (Portugal standard stays on its own latest-release URL,
  other maps use the configurable `europePackBaseUrl`; rally packs are `rally-<slug>.zip`). Added
  `.github/workflows/europe-maps.yml` (`workflow_dispatch`: comma-separated slugs or `all`, variant
  `standard`/`rally`/`both`, publishes assets + checksums to the `maps-europe` release).
- Multi-map app support: `NationalPackManager` keyed by region id (independent placeholder/install/
  cancel/delete per map, `includesTracks` detection on update), `OfflineRegionManager` redownload/update
  routing per region and bounding-box selection across installed national packs (skipping packs that
  cannot cover the endpoints), generic manifest parsing and source detection; *Mapas offline* now has
  a searchable European map catalog with installed filter, rally-pack switch, per-map download/retry/
  cancel/update/replace-with-rally actions and installed-rally detection; Settings has the European
  package base URL; `NavigationScreen` selects the smallest installed pack covering position/route,
  shows the active offline map name and focuses the pack when the stale GPS fix is outside its bounds.
- Rally mode: `AppSettings.rallyMode` (DataStore) + Settings switch; `RallyRouting` cost multipliers
  (>=1 so A* heuristic remains admissible) applied in `OfflineRouter` and `CompactNationalRouter`;
  `RouteRequest`/`Route` carry `rallyMode`, offline snapshots persist it, `avoidUnpaved` is ignored in
  rally mode, routing prefers offline graphs and skips automatic route ranking, online fallback shows
  an explicit notice that online providers do not guarantee track preference, and Navigation shows a
  persistent RALLY MODE badge with a caution about track condition/traversability/legality.
- Tests added: `EuropePackCatalogTest` (coverage, canonical Geofabrik paths, accent/slug search,
  standard/rally URL construction, unknown lookups), rally differential tests in `OfflineRouterTest`
  and `CompactNationalGraphTest` (paved vs dirt track graph selects pavement normally and track in
  rally mode; compact track class 15), manifest `includesTracks` assertions. **210 unique tests, 30
  classes, 0 failures; debug and release APKs build.**
- Emulator verification (Android 15 API 35 x86_64, debug APK): catalog shows 53 maps with search and
  installed filter; Andorra rally pack downloaded from local HTTP server (`GET /rally-andorra.zip 200`),
  installed as `Andorra (rally)` with 102,511 directed segments and `includesTracks=true`, coexisting
  with the existing Portugal pack; local basemap rendered Andorra with paved/primary/track colours;
  stale GPS outside the pack correctly focused Andorra bounds; Rally mode toggle persisted, Navigation
  showed the RALLY MODE banner and planned/started an offline route (`Rota offline (grafo local)`,
  `Rally: caminhos de terra`) in the active navigation screen. Differential track-vs-paved path choice
  was verified by unit tests (parallel paved/track graphs) rather than a manual emulator pair.
- Release publication: tag `v1.1.0` published debug APK, unsigned release APK, rebuilt
  `portugal-national-pack.zip` and `SHA256SUMS.txt`, and the `maps-europe` release now carries standard
  and rally packs for Andorra, Monaco, Liechtenstein, Malta, Luxembourg, Faroe Islands, Isle of Man and
  Guernsey–Jersey (17 assets including checksums, all URLs verified HTTP 200); the landing page and
  `OFFLINE_MAP_MANAGEMENT.pdf` were rebuilt and served from GitHub Pages.
- Limitations: other European standard/rally packs must be generated by the workflow (or locally) and
  published to the configured base URL; large-country rally packs can be very large (e.g. Luxembourg
  rally pack is ~17 MB); cross-border routing between separate country packs is not merged
  automatically; rally mode only expresses a preference and does not guarantee track
  conditions/legality; online providers do not implement rally preference.

### Phase 18 — Automatic download of the current region — COMPLETE (unit tests + build + emulator verified)
- Added `AppSettings.autoDownloadCurrentRegion` (default off) and `autoDownloadRegionRadiusKm` (default
  5 km) with DataStore keys; UI toggle in *Mapas offline* and Settings → Navegação e encaminhamento,
  plus radius slider (1–15 km) and status/“Verificar agora” action in *Mapas offline*.
- Added pure `AutoRegionPolicy` (offline-maps): clamps radius, builds a `CreateRegionRequest` around
  the GPS point (OSM road data always; embedded/vector tiles only when the selected source allows
  offline style downloads; auto-update mirrors the Wi-Fi auto-update setting), and detects existing
  non-national regions whose bounds cover the point (national packs are ignored so street-level
  auto regions still work). `OfflineRegionManager.coveringRegion` exposes the lookup.
- Added `CurrentRegionAutoDownloader` (app): runs while the app process is alive when opted in;
  observes settings changes, location updates (30 s / 500 m) and the default network callback;
  checks validated Internet (`NET_CAPABILITY_INTERNET` + `NET_CAPABILITY_VALIDATED`), online-services
  setting and location permission; skips covered positions; uses a 10-minute attempt cooldown;
  delegates to the existing Overpass/MapLibre/WorkManager region pipeline without new permissions;
  exposes human-readable status in *Mapas offline*.
- Tests: `AutoRegionPolicyTest` (5 tests: request/bounds, radius clamping, tile-source policy,
  covering-region detection incl. national/malformed exclusion, settings defaults); **215 unique tests,
  31 classes, 0 failures; debug/release builds succeed.**
- Emulator verification (Android 15 API 35): with Wi-Fi and mobile data disabled, enabling the toggle
  showed `Sem Internet: download automático da região atual em espera.`; enabling Wi-Fi caused the
  network callback to trigger automatically, creating `Região automática 38.722, -9.139` and starting
  the WorkManager download (the public Overpass endpoint returned HTTP 502 during the check, proving
  the pipeline was invoked; the region card exposes retry/manual recovery). No duplicate region is
  created for the same covered point.
- Limitations: monitoring runs while the app process is alive (delegated download continues under
  WorkManager; not a periodic background-location service); a position covered by any existing
  non-national region (including FAILED/CANCELLED) is skipped until the user deletes/retries it;
  requires location permission, online-services setting and validated Internet; public Overpass/
  OpenFreeMap availability and per-download limits still apply.

### Phase 19 — Navigation screen crash hardening — IMPLEMENTED (build + emulator smoke tested)
- Investigated the reported "clicking Navegação crashes the app" issue on the Android 15 API 35 emulator with the exact published debug APK under fresh data, no location permission, no Internet, old/new Portugal packs, multiple national packs, Rally mode, active/planned routes, failed/running auto-region downloads and pack downloads; all opened successfully. No Java stack trace reproduced locally.
- Defensive fix in `NavigationScreen`: `MapView` construction, `onCreate`/lifecycle callbacks, `getMapAsync` and camera setup are wrapped so a device-specific MapLibre/native/initialization failure shows an in-screen fallback message instead of crashing the process; style/overlay/camera effects remain guarded. `RoadCopilotApp` now records the last uncaught exception stack in `getExternalFilesDir()/last_crash.txt` (or `filesDir`) before delegating to the default handler, for diagnosis on affected devices if a native/runtime failure persists.
- Verified full `test` suite (215 tests, 31 classes, 0 failures), debug/release APK builds, and Navigation smoke test on the API 35 emulator.

### Phase 20 — Real-time TTS pacing (no announcement dumps) — COMPLETE (unit tests + build verified)
- Root cause: `CopilotEngine` could schedule every curve within the lead window, every maneuver within the advance window and multiple hazard groups in the same `onVehicleState` update; the speaker loop then played the accumulated queue back-to-back with no feedback/expiry. On dense routes this dumped a burst of announcements at once instead of real-time guidance.
- Scheduler fix: at most one new request per `onVehicleState` update in safety-first order (hazards → curves → maneuvers); only the active/current curve is scheduled until passed; only the next upcoming maneuver is scheduled; point-hazard groups emit one merged group per update with remaining groups deferred; sequence summaries consume the update slot. Added `onSpeechStarted`/`onSpeechFinished` gating so no backlog is generated while TTS is speaking. Queued stale items expire in `dropObsolete` (curves 25 m past entry, others 20 m behind); `SpeechRequest.isStaleAt` filters stale guidance; the audio loop records `SKIPPED_STALE`, pauses 500 ms after spoken utterances, and calls the speech-active hooks in a `finally` block.
- Tests added: `denseRouteEmitsAtMostOneAnnouncementPerTickAndNoneWhileSpeaking` and `staleTargetsExpireInsteadOfBeingSpokenAfterPassing`; `curveText` preserves the following-curve phrasing for catch-up announcements. **217 unique tests, 31 classes, 0 failures; debug/release APKs build.** Emulator Navigation smoke test remains functional.

### Phase 21 — Offline recalculation when off route — COMPLETE (unit tests + build verified)
- Deviation detection (`MapMatcher`) now falls back to observed position displacement when the
  location provider reports missing/zero speed, keeping the three-fix off-route hysteresis and
  frozen route progress intact; reported speed still drives the continuity window so implausible
  jumps remain rejected.
- `NavigationSessionManager` keeps the active route's captured `OsmCorridor` (from the snapshot or
  the initial analysis) and, during deviation recalculation, tries downloaded regional/national
  graphs first and then builds/caches a local `OfflineRoadGraph` from the captured corridor to route
  with `OfflineRouter` when no downloaded graph covers the new position/destination. The updated
  route snapshot retains the corridor; errors explain when no offline road data covers the new
  position. `recalculateRoute` uses the same offline-first calculation with this fallback and works
  with network disabled.
- Tests added: `NavigationTest.offRouteIsDetectedFromPositionMovementWhenReportedSpeedIsMissing`
  and `OfflineRouterTest.corridorGraphReroutesFromOffRouteSideStreetBackToDestination`; **219 unique
  tests, 31 classes, 0 failures; debug/release APKs build.**
- Limitation: the corridor fallback is built from road ways captured around the original route
  (usually ~35 m buffer) and the router snaps up to 600 m; large deviations outside downloaded map
  coverage still require a downloaded region/country pack.

### Phase 22 — Map-first navigation screen and camera orientation controls — COMPLETE (build + emulator smoke verified)
- Default app section changed to `NAVEGACAO` (map as main screen). With no route the screen shows the
  full-screen map plus compact destination search bar/long-press; once a route is planned the search
  bar collapses to a destination row with `Novo destino`, and a `TabRow` exposes `Navegacao` /
  `Rota completa` tabs. Active navigation defaults to `Navegacao` close view; `Rota completa` frames the
  full trail; returning to `Navegacao` resumes vehicle following.
- Added vehicle bearing to `NavigationUiState` (`vehicleBearingDegrees`, GPS bearing or route heading
  fallback). Active camera follows the vehicle at close zoom (17.4 2D / 16.8 3D) with 2D/3D tilt
  (0°/50°). Bottom map controls provide `2D`, `3D`, `Bussola` (sensor rotation-vector compass with
  accelerometer/magnetometer fallback, smoothed heading) and `Movimento` (heading-up aligned with
  vehicle movement); both unselected is north-up. Real-time maneuver, curve, hazard, voice and
  intelligence warnings remain in the active HUD.
- Build/test verified (219 tests, 31 classes, 0 failures); emulator smoke check performed for the
  map-first screen.

### Phase 23 — Clean map screen, menu sections and customizable overlays — COMPLETE (build + emulator smoke verified)
- Removed the overlaid `Navegacao` / `Rota completa` tabs from the map. `Mapa` (renamed from
  `Navegacao`, default section) and `Rota completa` are now drawer sections. The map section hides
  the top app bar and renders full-screen with only a small floating menu button, a compact
  destination search bar when no route is planned (or a small search pill when a route exists), and
  a tiny OSM attribution.
- `Rota completa` is a dedicated route-overview screen: map preview framing the whole route,
  route/destination summary, alternatives with ranking, start/stop navigation, full turn-by-turn
  itinerary and developer simulation info. Starting navigation returns to the map; route planning
  from the map search/long-press opens the overview; the map fits a planned route and follows the
  vehicle in close view once active.
- New `MapOverlayElements` settings model (validated/normalized comma-separated keys, default clean
  selection: search, distance, speed limit, speed, ETA, camera controls) plus Settings →
  *Mapa — elementos sobrepostos* with 17 toggleable options (search, maneuver, destination, status,
  distance, duration, ETA, speed, speed limit, next curve, next hazard, voice, GPS/off-route,
  intelligence, profile, Rally mode and camera controls) and clean-default/show-all/clear presets.
  The default active HUD shows only remaining distance, speed limit, current speed and ETA as
  compact translucent tiles plus the 2D/3D/compass/movement toggle row; other alerts/overlays appear
  only when enabled. OSM attribution is always displayed.
- Build/test verified (224 tests, 32 classes, 0 failures); emulator smoke check on `roadcopilot_test`
  confirmed the clean map, drawer entries `Mapa` / `Rota completa`, route-overview empty state and
  the overlay customization card in Settings.

### Phase 24 — Bicycle mode, GPX route manager, vehicle garage and vehicle-aware route/gear options — COMPLETE (build + emulator smoke verified)
- **Bicycle mode**: `VehicleType` (CAR/VAN/MOTORCYCLE/BICYCLE/E_BIKE/E_SCOOTER), `BikeType` (ROAD/MOUNTAIN/HYBRID)
  and vehicle properties (chainring/cassette teeth, weight, max load, consumption, battery/Wh-km)
  added to `VehicleConfig`, with Room schema v5 migration (`MIGRATION_4_5`) and profile JSON
  serialization. `RoutePlanPolicy` maps cycle-like vehicles/profile to `RoutingProfile.BICYCLE`,
  forces no-motorways, adjusts avoid-unpaved for road/e-scooter vs mountain and disables Rally.
  Both offline routers (`OfflineRouter`, `CompactNationalRouter`) now route bicycles with
  cycle-friendly speeds/cost multipliers; `OfflineGraphBuilder` includes bicycle-accessible
  cycleway/path/footway edges (car router filters them) and compact graph road-class table extended.
- **GPX & route manager**: `GpxCodec` parses `trkpt`/`rtept` (with optional `<ele>`), builds routes
  with synthesized depart/arrive steps and exports GPX with interpolated elevation; tests cover
  track/route parsing, invalid files, elevation and roundtrip. New `Rotas e GPX` drawer screen
  imports via storage picker, saves current planned/active route with snapshot, lists saved routes,
  loads into `Rota completa` (`loadSavedRouteForPlanning`), starts navigation from snapshot, exports
  GPX and deletes. Emulator verified real GPX import from Downloads (`Teste GPX Emulador`, 1.0 km,
  bicycle profile, snapshot available) and load into route screen.
- **Vehicle garage & catalog**: `VehicleCatalog` includes a complete searchable catalog (accent-
  insensitive and type-filterable) of cars, vans, motorcycles, road/mountain/hybrid bicycles,
  e-bikes and e-scooters with indicative complete properties (torque curves, gear ratios/final
  drive, wheel radius, mass/load, consumption or Wh/km, chainring/cassette teeth). New `Garagem`
  drawer screen shows active vehicle properties, catalog search/add/select/edit and user vehicles;
  shared `VehicleEditorDialog` edits all properties including bicycle teeth, bike type, mass/load,
  torque curve and energy data. `AppContainer.deleteVehicle` protects default/active vehicle.
- **Vehicle selection & route options**: `RouteOverviewContent` now offers vehicle chips, route-type
  chips (`RouteStrategy`: Recomendada, Mais curta, Menos subida, Estrada, Mais fácil, Menor consumo,
  Sem portagens, Sem autoestradas) adapted per vehicle, cargo load field, origin/destination search
  planner, automatic replan on vehicle/strategy change, and replan button for cargo changes. Provider
  requests, offline routers and `IntelligentRoutePlanner` use normalized options; ranking includes
  per-strategy ordering with elevation samples fetched online for `LOWEST_ELEVATION`, toll/motorway
  fractions from road segments, and `VehicleEnergyEstimator` (fuel L, electric Wh, bicycle/E-bike/
  scooter effort) for `LOWEST_CONSUMPTION`; tests cover all strategies and bicycle energy ranking.
- **Vehicle-aware gear advisor**: `VehicleShiftModel` implements no-OBD car gear choice from speed,
  grade, cargo, mass, ratios/final drive, wheel radius and torque curve (plus automatic-box advice),
  OBD complement gear inference from RPM/speed/ratios, and bicycle cadence/ratio advice using
  chainring/cassette teeth and bike type (road/mountain/hybrid, e-bike) with cadence and development;
  e-scooters get no-gear/energy advice. `GearRecommendation` carries chainring/sprocket/cadence/
  development/model flag; dashboard gear card displays them and hides manual car gear controls for
  bicycles. Cargo load is passed from settings into live evaluation; emulator smoke verified bicycle
  active navigation with clean HUD and vehicle screen without crashes.
- Build/test verified: **239 tests, 36 classes, 0 failures**; debug/release APK build.

### Phase 25 — All European languages (UI, voice, routing, search) — COMPLETE (build + emulator smoke verified)
- Added `LanguageCatalog` (48 European language tags/native names including all EU languages, EFTA/UK,
  Balkans, Eastern Europe and regional languages: Faroese, Welsh, Irish, Scottish Gaelic, Breton,
  Corsican, Occitan, Romansh, Catalan, Galician, Basque, Georgian, Armenian, Azerbaijani) and
  `AppSettings.appLanguage` (DataStore key `app_language`, normalized to the catalog).
- Added runtime `UiTranslator`: per-language JSON dictionaries in `app/src/main/assets/i18n`
  (46 generated dictionaries with 1,211 UI strings each; Portuguese is the source language and
  missing entries fall back to English). `LocalAppLocalizer` in design-system translates Material
  components (`SectionCard`, `MetricTile`, `StatusBadge`, `SpeedGauge`, etc.); a package-level
  `Text` wrapper in `app.ui` localizes all Compose texts/dialogs/fields/buttons, and snackbars are
  translated before display. Settings → *Idioma da aplicação* shows the current language and opens a
  scrollable dialog listing all 48 languages; selecting one calls `setAppLanguage`, which reloads the
  dictionary immediately, switches the active voice profile language and re-checks TTS availability.
- Voice language chips list all `LanguageCatalog` languages; Nominatim search uses the app language
  base code; Valhalla receives the BCP-47 locale tag (pt-PT/en-US preserved for compatibility);
  `ManeuverTextGenerator` and GPX depart instructions were localized for Portuguese, English, French,
  Spanish, Italian, German and Polish (English fallback otherwise); OSRM fallback instructions reuse
  that generator.
- Key navigation/settings labels were reviewed for the core languages (e.g. Settings/Definições,
  Intelligence, Gear shift advisor, route type, language labels). Technical/long strings are
  machine-translated and marked as indicative in release notes.
- Build/test verified: **244 tests, 37 classes, 0 failures** (LanguageCatalog and localized routing/GPX
  tests added); emulator smoke check with live French UI confirmed immediate translation of settings,
  drawer/profile cards and persisted language selection; debug/release APK build.

### Phase 26 — Release-only publishing (no debug APK) — COMPLETE
- Release workflow `.github/workflows/android-release.yml` now runs only `:app:assembleRelease` and
  refuses to publish any `*debug*` asset; release build explicitly sets `isDebuggable = false`.
  Assets are now `app-release-unsigned.apk`, `portugal-national-pack.zip` and `SHA256SUMS.txt`.
- Website download/hero sections point to `app-release-unsigned.apk`, filter out any debug APK from
  release listings and state that only release builds are published. README and release notes
  updated accordingly. Version bumped to 1.3.1 (versionCode 15).

### Phase 27 — Named release APK assets across all releases — COMPLETE
- Release workflow now publishes `RoadCopilot-vX.Y.Z.apk` (tag-derived) and the stable alias
  `RoadCopilot-latest.apk` in addition to `portugal-national-pack.zip` and `SHA256SUMS.txt`; debug
  APKs remain prohibited. Version bumped to 1.3.2.
- A one-off `Normalize release APK asset names` workflow (`fix-release-assets.yml`) used the GitHub
  Actions token to migrate every historical release (v1.0.0–v1.3.1): uploaded
  `RoadCopilot-v<tag>.apk`, added `RoadCopilot-latest.apk` to the latest release, regenerated
  `SHA256SUMS.txt`, removed legacy `app-release-unsigned.apk`/`app-debug.apk` assets and updated
  release notes. Website hero/download links use `RoadCopilot-latest.apk`; release list shows the
  versioned APK and latest alias.

### Phase 28 — Signed installable release APKs — COMPLETE
- Added the open-source release signing configuration (`app/build.gradle.kts`,
  `release/roadcopilot-release.jks`, `release/README.md`) so `:app:assembleRelease` produces the
  signed `app-release.apk` (`isDebuggable = false`) instead of an unsigned APK.
- Release workflow now requires the signed `app-release.apk`, verifies it with `apksigner verify`
  before publishing, and uploads it as both `RoadCopilot-vX.Y.Z.apk` and `RoadCopilot-latest.apk`.
  Debug APKs remain prohibited. Website, README and release notes updated to state that the
  published APK is signed and directly installable. Version bumped to 1.3.3 (versionCode 17).

### Phase 29 — Expanded vehicle catalog (2000 onwards) — COMPLETE
- `VehicleCatalog` expanded from 56 to 249 entries, all road/motor vehicle models with model years
  from 2000 onwards: 127 cars, 35 vans, 22 trucks and 44 motorcycles, plus the existing bicycles,
  e-bikes and e-scooters. Entries include indicative gear ratios, final drive, torque curves,
  wheel radius, mass/load, tank capacity and consumption/energy data.
- Added `VehicleType.TRUCK` ("Camião"/"Truck") with its own Garage filter, truck helper and heavier
  average-speed estimate (45 km/h) in `RoutePlanPolicy`; vans are searchable as "carrinha" and all
  road vehicles filterable by type. Garage result limit raised to 250 so the full catalog is
  browsable. `VehicleCatalogTest` now verifies unique IDs, category coverage, years >= 2000 and
  `VehicleConfig.validate()` for every combustion/hybrid catalog entry.

### Phase 30 — GPS start, editable route endpoints and GPX trail joining — COMPLETE
- Starting navigation now checks the current GPS position for planned and saved routes: when on
  the route it seeds the tracker at the nearest along-track point, and when off the route it
  recalculates from the current GPS position to the destination (using the saved snapshot corridor
  when available). Off-route automatic recalculation continues during navigation.
- `Rota completa` now exposes origin/destination editing for the current route (place search for
  both points and "Usar posição atual (GPS) como origem"), with recalculation using the active
  vehicle/strategy options. Saved routes can be loaded with "Carregar / editar pontos".
- Added `GpxJoinPlanner` (`findJoin`, `onRoute`, `trimRouteToStart`, `joinWithConnector`): in GPX
  mode starting or deviating off the trail calculates the shortest connector route to the nearest
  trail point and prepends it to the remaining GPX trail; when already on the trail it trims the
  trail to the current position. Both start and off-route recalculation use this join logic, and
  the nature of the GPX steps remains in the route with a localized join instruction.
- Tests added for GPX joining/trimming and for seeded current-position tracking; `:routing:test`,
  `:navigation:test` and `:app:compileDebugKotlin` verified.

### Phase 31 — "Conduzir" 3D symbol HUD mode — COMPLETE
- Added `AppSection.DRIVE` ("Conduzir"), a full-bleed heading-up 3D map (tilt 58°, zoom 18.2)
  focused on the current GPS position. During active navigation it follows route progress/bearing;
  without an active route it streams live location updates from the location provider.
- Added MapLibre `SymbolLayer` vehicle markers with generated top-down bitmaps for car, van, truck,
  motorcycle, bicycle, e-bike and e-scooter selected from the active garage vehicle profile.
- Added `DriveWarningSelector` (`road-analysis`) selecting the next curve (including inside-curve
  state), first subsequent opposite-direction counter-curve, nearest hazards (max 2), next maneuver
  and mapped speed limit. `DriveHud` renders them as Canvas-drawn traffic-sign symbols: curve
  warning triangles whose arrow curvature plus 5 coloured strength pips encode curve force, smaller
  counter-curve sign, hazard triangles with type-specific glyphs and severity borders, a blue
  maneuver arrow sign, speed-limit disc and compact current-speed digits. Only small distance chips,
  speed digits, menu/route icon buttons and attribution remain as non-symbol UI.
- Tests added for curve/counter-curve/strength selection, hazard/maneuver/speed-limit selection;
  release build and emulator smoke check confirmed 3D rendering and vehicle marker display.

### Phase 32 — "Pedestre" walking mode — COMPLETE
- Added `AppSection.PEDESTRIAN` ("Pedestre"), a full-bleed heading-up 2D map (zoom 18.6) focused on
  live GPS with a generated pedestrian marker bitmap, shared live location follow when idle and
  active-route GPS focus during navigation.
- `PedestrianHud` provides a minimal symbol HUD: enlarged next maneuver arrow sign with distance
  chip, hazard signs, GPS/off-route status sign and destination flag with remaining-distance chip;
  only numeric distances remain as text. Top-left symbol buttons open the menu, start walking
  navigation, open Rota completa or request location permission.
- Pedestrian planning uses the explicit `FOOT` profile via route `profileOverride`: search bar and
  map long-press plan walking routes; `RoutePlanPolicy` now preserves explicit `FOOT` even when a
  bicycle is the active vehicle and disables Rally mode for walking. The `FOOT` profile is preserved
  during start/recalculation/GPX connector routing (`OSRM foot` / Valhalla `pedestrian`, 5 km/h fallback speed).
- Tests added for forced foot profile with a cycle vehicle and walking average speed.

### Phase 33 — Black mirrored windshield "HUD" mode — COMPLETE
- Added `AppSection.HUD` ("HUD") as a full-black screen whose main content is horizontally mirrored
  via `graphicsLayer(scaleX = -1f)` so the windshield reflection reads correctly; a subtle
  non-mirrored menu button remains available for direct touch.
- `HudMapCanvas` renders a minimalist local heading-up map entirely in Compose Canvas: nearby OSM
  corridor roads (from the active/loaded route snapshot) in dim grey by road class, a dark road bed
  along the route, travelled path dimmed, remaining route ahead in bright cyan with glow, destination
  marker when in view and a white/cyan vehicle chevron. `NavigationUiState.nearbyRoads` is populated
  from the captured OSM corridor on session start/recalculation/loaded route.
- HUD overlay reuses symbol warnings (curve + strength, counter-curve, hazards, maneuver arrow,
  GPS/off-route status), large mirrored speed digits (red when over mapped limit), speed-limit disc,
  remaining-distance chip and tiny mirrored OSM attribution; rest of the screen stays black.
- Verified release build, full test suite and emulator smoke check (black HUD, mirrored attribution,
  heading-up chevron, menu button).

### Phase 34 — Release v1.3.4 — COMPLETE
- Version bumped to 1.3.4 (versionCode 18); release workflow body updated with the v1.3.4 feature
  summary and README example updated. Signed release APK artifact `RoadCopilot-v1.3.4.apk` /
  `RoadCopilot-latest.apk` published through the tag-triggered Android Release workflow.

### Phase 35 — Fix Conduzir/HUD information visibility — v1.3.5
- Planned routes now receive an immediate local `RouteAnalysis` (curves, hazards, maneuvers, speed limit
  when mapped) and saved/loaded routes are re-analysed, so Conduzir and HUD show warning symbols and
  road route data before navigation starts as well as during navigation.
- Added GPS speed fallback (`gpsSpeedKmh` in UI state + live fix speed/position-derivative fallback)
  so current speed displays without active OBD/GPS speed source; route/roads, warnings, remaining
  distance and speed are visible in both modes even before pressing start.
- Added start-navigation / route-overview symbol controls to Conduzir and HUD (non-mirrored subtle
  controls in HUD), moved control columns out of the warning area, and rendered the centered
  vehicle/pedestrian marker in Compose HUD for reliable display over the focused map.
- Verified on emulator with a planned route: Conduzir shows route + car marker + warnings + speed;
  HUD shows mirrored route ribbon + warnings + remaining distance + speed; full tests and release
  build pass. Version bumped to 1.3.5 (versionCode 19).

### Phase 36 — Low-poly 3D vehicle markers — v1.3.6
- Added `Vehicle3D.kt` with a self-contained procedural low-poly mesh generator (no external model
  assets or downloads): car, van, truck, motorcycle, bicycle, e-bike, e-scooter and walking pedestrian
  meshes built from boxes/frustums/cylinders with flat shading, painter depth sorting, perspective
  projection matching the 3D map pitch (32° camera elevation) and ground shadow.
- Rendered the 3D marker centered on the GPS position in Conduzir, in the mirrored HUD map (active
  vehicle or pedestrian for FOOT routes) and in Pedestre. Verified emulator screenshots for both
  Conduzir and HUD; release build/tests pass. Version bumped to 1.3.6 (versionCode 20).

### Phase 37 — Map orientation modes and free navigation in Conduzir/HUD — v1.3.7
- Added `LiveMapMode` (`GPS_HEADING_UP`, `GPS_NORTH_UP`, `FREE`) shared between Conduzir and HUD,
  with three camera buttons in both modes. GPS locks and recentres heading-up, Norte locks and
  recentres north-up, Livre leaves the map completely free to pan/zoom/rotate (Conduzir also
  supports two-finger tilt and exposes all MapLibre gestures).
- Any map gesture in Conduzir (via `OnCameraMoveStartedListener.REASON_API_GESTURE`) or HUD
  auto-switches to Livre; GPS/Norte re-lock. The MapLibre vehicle marker uses the projected GPS
  screen position (with camera-move tracking) so it moves/rotates correctly when the map is free.
- The custom mirrored HUD Canvas now has an independent free camera (center, zoom, bearing, fixed
  base radius so speed changes do not rescale the view) with pan/pinch-zoom/two-finger-rotate
  gestures and centroid-anchored transforms; the 3D vehicle marker is drawn at the projected GPS
  position. Verified on emulator in both Conduzir and HUD (GPS, Norte, swipe auto-unlock/Livre,
  route/roads free pan, GPS relock); release build/tests pass. Version bumped to 1.3.7 (versionCode 21).

### Phase 38 — Movement-gated, route-focused TTS — v1.3.8
- Movement gating in `NavigationSessionManager`: tracks confirmed vehicle movement with hysteresis
  (start >= 3 km/h sustained 800 ms, stop <= 1 km/h sustained 1.2 s) plus route-progress fallback
  when no speed reading exists; exposes navigation-active/moving flags to `AppContainer`.
- Speaker loop now refuses to speak unless navigation is active and the vehicle is moving, never
  dequeues while parked (no backlog), cuts speech immediately when the vehicle stops, and requeues
  interrupted route guidance if still fresh when movement resumes.
- `CopilotEngine` never schedules or marks route announcements during standstill, rejects external
  speech while stopped, and prioritizes maneuvers before hazards/elevation before curves so turn
  instructions are not starved. Non-route chatter from gear advice, intelligence summaries,
  environmental/memory advisories, diagnostics and fuel is visual/replay-only; spoken output is
  limited to route guidance (maneuvers/curves/hazards/elevation) and critical safety alerts.
- Added unit tests for stationary silence/no delivery, movement resume, maneuver priority over
  curves, and route-guidance speech classification. Full tests and release build pass; version
  bumped to 1.3.8 (versionCode 22).

### Phase 39 — Dirt roads ("Caminhos de terra") — v1.3.9
- Added `RouteStrategy.DIRT` ("Caminhos de terra" / "Dirt roads") visible in Rota completa and
  Settings for motor vehicles; `RoutePlanPolicy.normalize` turns it into `rallyMode = true` with
  `avoidUnpaved = false`, while bicycle/foot profiles hide it.
- Online dirt routing: when a dirt/rally route is requested without a track-capable offline graph,
  `NavigationSessionManager` fetches a wide resampled OSM corridor (Overpass `around`, 200 m radius,
  up to 80 points / ~22 km), builds a local graph including tracks/unpaved ways and `path` ways with
  explicit motor access, and reruns A* in rally mode. The paved baseline is kept as alternative; the
  standard-pack gap is detected via `OfflineRoutingProvider.hasDirtCapableGraph()` (manifest
  `includesTracks`, rally source, or Overpass regions/corridors) so a standard country pack no longer
  silently overrides dirt requests while online. Long routes online and offline-without-rally get a
  clear notice to download a rally pack.
- Graph/router: `OfflineGraphBuilder` maps motor-accessible `path` ways into dirt track edges while
  bicycle-only paths remain non-car; `RallyRouting`/`OfflineRouter` treat track/path/unpaved edges as
  dirt; `IntelligentRoutePlanner` handles DIRT ranking/summary. Added tests for DIRT policy, dirt
  path routing and exclusion of bicycle-only paths, and Overpass dirt corridor resampling/limits.
  Full tests and release build pass; version bumped to 1.3.9 (versionCode 23). This release also
  contains the movement-gated route-focused TTS fix (driving-copilot engine changes committed here).

### Phase 40 — Navigation accuracy, route intelligence and driving copilot overhaul — v1.4.1
- Introduced an authoritative immutable versioned `NavigationSnapshot`, explicit navigation state
  machine (`IDLE`, `INITIALIZING`, `WAITING_FOR_GPS`, `NAVIGATING`, `GPS_DEGRADED`, `OFF_ROUTE`,
  `REROUTING`, `RECOVERING`, `ARRIVED`, `STOPPED`), session identity and route-generation authority
  (`SessionRouteAuthority`) with stale-result rejection across UI, Android Auto, copilot and trips.
- Rebuilt GPS processing: `GpsPositionFilter` validates coordinates/timestamps/staleness/order/
  accuracy/jumps and plausible acceleration; estimates speed when missing/zero/incorrect; suppresses
  stationary jitter; adapts alpha-beta position filtering; separates heading from route direction
  with low-speed gating and confidence recovery.
- Rebuilt route matching/progress: windowed cumulative-distance search, accuracy/heading/continuity
  costs, wrong-carriageway detection, optional nearby non-route OSM corridor `RoadAlternative`
  spatial-grid discrimination, loop/repeated-geometry continuity, reverse/backward handling, off-route
  hysteresis and capped dead reckoning.
- Reconciled route geometry and provider metadata (`RouteGeometryReconciler`) for OSRM/Valhalla/
  offline/GPX/saved routes; added maneuver anchors, contiguous monotonic offsets and guaranteed
  DEPART/ARRIVE steps. Added maneuver selector/lifecycle tracker and tests for roundabouts, ramps,
  U-turns, consecutive turns, loops, reversing and arrival.
- Made rerouting transactional (invalidation, token validation, timeouts, geometry/endpoint checks,
  atomic route install, recovery cancellation, stale result rejection).
- Centralized copilot decisions and scheduling: request session/generation/expiry/confidence/
  relevance contracts, decision log, silence by default off-route/stopped/degraded, consolidation,
  dedupe history, urgency separate from static priority, mandatory maneuver preemption, one active
  utterance and controlled interruption. Extracted pure `SpeechPlaybackController` and
  `CarNavigationStateMapper`; TTS timeout/failure never auto-retries; Android Auto/HUD/UI share the
  same snapshot.
- Added deterministic `NavigationSimulation` with production pipeline/scheduler/TTS fake and
  `SimulationCorrectnessChecker`; in-app `CoDriverSimulatorEngine` migrated onto the production
  pipeline and scheduler. Added robustness tests for malformed/incomplete provider responses and
  bounded network timeouts.
- Added `docs/navigation_copilot_audit.tex`, `navigation_copilot_architecture.tex`,
  `navigation_copilot_validation.tex` (+ compiled PDFs). Full test suite: 318 unique tests in 45
  test classes, 0 failures; debug/release APKs build and release APK verifies with `apksigner`
  (v2). Version bumped to 1.4.1 (versionCode 25); the v1.4.0 tag was not published as a release
  after the CI build hit a transient KSP plugin repository-resolution failure, so the release
  workflow now retries the Gradle build before publishing.
- Remaining limitations: device/emulator runtime validation could not be completed in this
  environment (headless emulator attempt blocked by host disk space ~1.6 GB free), and real Android
  TTS/audio focus, GPS multipath, Bluetooth OBD and physical Android Auto head-unit/audio-device
  switching remain hardware/manual verification items. Full multi-road map-database matching is
  intentionally not implemented; active-route matching is supplemented by corridor-road alternatives.

## Documentation status
- `ROAD_COPILOT_SPECIFICATION.tex` (v1.0 + extended scope + advanced intelligence sections),
  `ADVANCED_INTELLIGENCE.tex` and 16 other subsystem `.tex` documents compile with `pdflatex` (18 total).
  Documents describe actual algorithms and tests; limitations are stated explicitly.
  `IMPLEMENTATION_PROGRESS.md` (this file) is the living status record.

## Priority remaining work before a production release
1. Run the app on a real device: permissions, MapLibre rendering (online and offline packs),
   foreground service, notification, Compose UI flows, Room migrations and national-pack memory/load
   time on low-end phones.
2. Test real ELM327 adapters (Classic and BLE) across vehicles; validate BLE characteristic discovery,
   reconnect and DTC flows.
3. Test Android Auto on a real head unit (Desktop Head Unit run verified); restrict host validator for Play;
   consider map tile rendering and adding RPM/coolant/fuel to permitted templates.
4. Instrumented tests: Room DAO/migration tests (including MIGRATION_3_4 and MIGRATION_4_5, replay/memory/learning
   tables), Compose UI tests for the Inteligência/Trips/Navigation screens, TelemetryRepository
   persistence, 3D replay rendering and simulator playback.
5. Live provider tests and production-grade defaults/self-hosted endpoints; verify Overpass bbox,
   Open-Meteo weather parsing against live responses and MapLibre offline pack downloads against the
   OpenFreeMap limits; profile long-trip performance of per-tick intelligence evaluation.
6. Persist in-progress trips periodically; schedule retention cleanup work; add GPS accuracy to UI
   state; display maintenance notes list.
7. Enable R8/resource shrinking and ABI splits for release size, add Baseline Profiles, profile on
   device.
