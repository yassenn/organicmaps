# Car data and fuel (`:libs:fuel`)

Car data from Android Auto, a low-fuel warning, cheapest reachable fuel stations on the route, and
real emergency numbers and places. Own module, own storage (`files/fuel/`, preferences `scar_fuel`),
own strings (English, Spanish) and settings screen. Nothing is sent to a server of ours.

## What is where
- Pure Kotlin, unit-tested: `SpainFeeds`, `GeoportalWorkbook`, `SpanishHours`, `SpainProvinces`, `PriceCache`,
  `PriceRepository`, `UserPrices`, `StationRanker`, `LowFuel`, `CarData` (hub), `Emergency`, `OfflinePlaces`.
- Android: `FuelCenter` (the running service object), `FuelSettings`, `StationSearch`, `FuelStops`, `FuelText`,
  `FuelActivity` with four pages (car data, stations, SOS, settings), `car/` (reader, session, car screens).
- Map lookup: `sdk/.../scar/OfflinePois.java` + `OfflinePoisJni.cpp` read fuel stations, hospitals, clinics,
  pharmacies and police from the downloaded maps, with phone, hours and brand where the map has them.

## Shared files touched (keep these few lines when merging)
- `android/settings.gradle`, `app/build.gradle` (dependency, three `allowedPermissions`), `libs/car/build.gradle`.
- `MwmApplication.java`: `FuelCenter.start`, `SqliteNearbyPlaceStore.migrate` in place of the removed bootstrap.
- `MapButtonsController.setupNearbyFab`: the chooser opens `FuelActivity` pages.
- `app/src/main/AndroidManifest.xml`: the two old nearby activities removed.
- `HazardAlertService.kt`: `lastSpeechElapsedMs`, set when a hazard is spoken.
- `CarAppSessionBase.java`: one lifecycle observer. `MenuScreen.java`: one grid item.
- `sdk/src/main/cpp/CMakeLists.txt`: one source file.
- `libs/nearby`: store version 2 deletes the sample rows (`NearbyDemoRows`); bootstrap, loader, sample file removed.

## Behaviour worth knowing
- Low fuel: car low flag, or percent at or below the limit (20), or range at or below the limit (80 km). One
  warning per crossing, one more at half the limit, re-armed 5 % / 20 km above. Only values from the running
  car session count; a remembered level never warns.
- Speech shares the navigation voice, which cuts off whatever is being said. A fuel warning waits until 8 s after
  the last radar warning; a radar warning never waits. A turn instruction can still collide with a fuel warning.
- Manual estimate (off by default): tank, consumption, level or "Filled up"; distance from location fixes.
  Always labelled "Estimated". Real car values win.
- Prices: Ministry service per province, only provinces the position or the route ahead touches; the all-Spain
  file only when that fails and only on an unmetered connection or after the driver confirms. Refreshed at most
  every 3 h, cached for offline, shown with their publication time, marked old after 24 h.
- Outside Spain no price is ever invented: stations come from the offline map as "No price data"; the driver
  may type in a price (kept on the phone with its date, old after 7 days, used in the ranking).
- Adding a stop while guided drops the app to planning; `FuelStops` starts guidance again once the route is built.
- Distances are shown in kilometres only.
- Privacy: car values, typed prices and settings stay on the phone. A price request tells the Ministry server
  only a province code, never a position.

## Before a public release
- Reuse terms of the price data were not found. Credit shown in the app:
  "Ministerio para la Transición Ecológica, Geoportal Gasolineras". Settle the terms first.
- The Ministry service has never answered from the development laptop (see below); its reader is tested only
  against archived responses.

## Price sources (Spain)
1. **Ministry REST**: `https://energia.serviciosmin.gob.es/ServiciosRESTCarburantes/PreciosCarburantes`
   + `/EstacionesTerrestres/FiltroProvincia/{2 digits}`; send `Accept: application/json`.
   NOT verified live: on 2026-12-25 every TCP connection from the dev laptop timed out (IPv4, 90 s).
   The Geoportal's own pages link to this host. The old host `sedeaplicaciones.minetur.gob.es` returns 503.
   Format taken from real 2026 responses of the old host (Internet Archive), sample in
   `src/test/resources/fuel/ministry_sample.json`. That the new host keeps it is an assumption
   (Ruta-Ahorro PR 7 reports the same paths and JSON).
2. **Geoportal file** (fallback): `https://geoportalgasolineras.es/resources/files/preciosEESS_es.xls`.
   Verified live 2026-12-25 16:46 UTC: HTTP 200, no login, 7,892,992 bytes, not compressed, sends `Last-Modified`
   (conditional GET not tried). 11,547 stations, all `Tipo venta` = P. All Spain in one file, so use it only when 1 fails.
   Its own header text says it is regenerated hourly. Reuse terms were NOT found; check before release.
   - OLE2 file (512-byte sectors, one DIFAT sector), stream `Workbook`, BIFF8, one sheet.
   - Row 0 `Fecha:` / `dd/MM/yyyy HH:mm`; rows 1-2 notes; row 3 headers; data from row 4. Every cell is text
     (LABELSST 0xFD, shared strings 0xFC + CONTINUE 0x3C, 53,805 strings). Find columns by header name, trimmed.
   - No station id and no province code: province is an upper-case name.
     `tools/read_geoportal_workbook.py` is the reference reader for the extracted stream;
     first rows are in `geoportal_rows_sample.json`.

Both: decimal commas, empty = no price, `Fecha` is Madrid time (REST hour has no leading zero).
`Margen` D right / I left / N none. Reject coordinates that are 0,0, swapped or outside Spain.
`Horario`: `L-D: 24H`, `L-V: 09:00-14:00 y 16:00-19:00; S: 9:00-13:30`, `L: 06:00-01:00` (past midnight).
Days L M X J V S D. A lone `L: ...` says nothing about other days: unknown, not closed.

When no source answers and the cache is empty: say "Prices unavailable, showing stations by distance" and list
offline-map stations. Never an empty list, never old prices shown as current. Needs a test.

## Province boxes (minLat minLon maxLat maxLon, observed station extent, 2026-11-07)
Pad them (about 0.1 degrees) and match on the device, so only province codes leave it.
```
01 ARABA/ÁLAVA 42.49 -3.12 43.15 -2.31
02 ALBACETE 38.15 -2.75 39.37 -0.94
03 ALICANTE 37.86 -1.05 38.86 0.19
04 ALMERÍA 36.71 -3.00 37.86 -1.66
05 ÁVILA 40.14 -5.34 41.13 -4.33
06 BADAJOZ 38.03 -7.17 39.36 -5.05
07 BALEARS (ILLES) 38.71 1.30 40.01 4.27
08 BARCELONA 41.20 1.40 42.25 2.76
09 BURGOS 41.57 -4.25 43.17 -2.70
10 CÁCERES 39.13 -7.30 40.38 -5.20
11 CÁDIZ 36.02 -6.43 36.93 -5.16
12 CASTELLÓN / CASTELLÓ 39.74 -0.70 40.66 0.48
13 CIUDAD REAL 38.43 -4.97 39.46 -2.69
14 CÓRDOBA 37.23 -5.44 38.57 -4.10
15 CORUÑA (A) 42.55 -9.27 43.73 -7.85
16 CUENCA 39.33 -3.08 40.45 -1.27
17 GIRONA 41.68 1.92 42.46 3.28
18 GRANADA 36.70 -4.28 37.98 -2.33
19 GUADALAJARA 40.30 -3.45 41.21 -1.68
20 GIPUZKOA 42.95 -2.54 43.36 -1.75
21 HUELVA 37.02 -7.41 38.14 -6.22
22 HUESCA 41.41 -0.79 42.77 0.56
23 JAÉN 37.41 -4.26 38.41 -2.56
24 LEÓN 42.08 -6.92 43.01 -4.98
25 LLEIDA 41.37 0.39 42.83 1.85
26 RIOJA (LA) 41.98 -3.01 42.58 -1.73
27 LUGO 42.47 -7.93 43.69 -7.02
28 MADRID 40.02 -4.48 41.13 -3.11
29 MÁLAGA 36.33 -5.34 37.27 -3.88
30 MURCIA 37.39 -1.97 38.62 -0.71
31 NAVARRA 41.93 -2.37 43.31 -0.94
32 OURENSE 41.83 -8.25 42.51 -6.98
33 ASTURIAS 43.04 -7.15 43.61 -4.56
34 PALENCIA 41.79 -4.97 42.89 -4.08
35 PALMAS (LAS) 27.75 -15.80 29.15 -13.46
36 PONTEVEDRA 41.91 -8.88 42.79 -7.94
37 SALAMANCA 40.34 -6.82 41.24 -5.20
38 SANTA CRUZ DE TENERIFE 27.71 -18.01 28.83 -16.21
39 CANTABRIA 42.81 -4.61 43.49 -3.15
40 SEGOVIA 40.71 -4.70 41.44 -3.38
41 SEVILLA 36.85 -6.32 38.09 -4.68
42 SORIA 41.17 -3.19 42.03 -1.93
43 TARRAGONA 40.53 0.28 41.54 1.62
44 TERUEL 40.06 -1.65 41.22 0.21
45 TOLEDO 39.35 -5.33 40.24 -2.99
46 VALENCIA / VALÈNCIA 38.74 -1.44 40.13 -0.07
47 VALLADOLID 41.18 -5.33 42.16 -4.11
48 BIZKAIA 42.99 -3.36 43.42 -2.50
49 ZAMORA 41.17 -6.84 42.09 -5.32
50 ZARAGOZA 41.12 -2.12 42.49 0.25
51 CEUTA 35.88 -5.34 35.89 -5.30
52 MELILLA 35.27 -2.95 35.30 -2.93
```

## Android Auto car data (from the androidx.car.app projected sources)
- Available, if the car sends it: model, energy profile, toll card, energy level (fuel %, battery %, low flag, range),
  speed (raw, displayed), mileage, accelerometer, gyroscope, compass, car location. EV status exists but is experimental.
- Not available: exterior dimensions (always unknown), climate (`getCarClimate` throws UnsupportedOperationException).
- Permissions per Android docs: CAR_FUEL (energy profile, energy level), CAR_SPEED, CAR_MILEAGE, all
  `com.google.android.gms.permission.*`; none listed for model and toll. Add them to `allowedPermissions` in
  `app/build.gradle`, or the APK permission check fails.
- Host API below 3: `getCarService(CarHardwareManager.class)` throws HostException, and `CarSensorsManager`'s constructor
  does not catch it. Hosts may also throw SecurityException on subscribe. Catch RuntimeException.
- `CarValue`: 0 unknown, 1 success, 2 unimplemented, 3 unavailable; timestamps are elapsedRealtime.
- Alerts (`AppManager.showAlert`) need API 5, show only on navigation templates, and take at most 2 actions.

## Real-file check (2026-12-25)
Geoportal file (feed time 25/12/2026 18:00 Madrid): HTTP 200, 7,887,872 bytes, 2.5 s. Read by `GeoportalWorkbook` in about
0.25 s on the laptop: 11,543 rows, 11,538 stations kept, 1 rejected (0,0 in Barcelona), all 52 provinces matched
by name, 11,320 with a diesel price. The file itself is not in the repository.
