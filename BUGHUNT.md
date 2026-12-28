# Bug hunt, 2026-12-28

Started from `work/staging-radar-here` at `03d4675c03`. Scope: the radar and hazard code, the app and car
screens around it, links from other apps, fuel, and the JNI and routing changes. The main gaps are listed
under "Not read". Tests: only the classes the fixes touch, by the owner's rule.

## Fixed

Tests are in `BugHunt20261228Test` (hazards), `WazeInteropTest` and `HazardsScreenTest`. "Seen failing" means
the test was run before the fix and failed.

| Id | Severity | Problem | Cause | Seen failing |
|---|---|---|---|---|
| BUG-008 | crash | A link with a stray `%` (`waze://?q=100%`) from any app or web page throws while it is opened | `URLDecoder` throws, nothing catches it | yes |
| BUG-001 | wrong warnings | "Warning distance" Near / Normal / Far changed nothing | the factor was applied by tests only | yes |
| BUG-002 | missed warnings | A camera for the way back was dropped when the route uses one road out and back | the direction was compared with the nearest segment only | yes |
| BUG-003 | missed warnings | An OpenStreetMap query that ran out of time was stored as an empty area for 7 days | HTTP 200 with a "runtime error" remark was taken for an answer | yes |
| BUG-004 | wrong warnings | Braking in front of police or a mobile camera repeated the warning | re-arming used the speed-dependent radius | yes |
| BUG-005 | lost data | Rows added on the server during a sync could be skipped for good | the time of the last tile was kept, not of the first | yes |
| BUG-006 | wrong route | A closed stretch could also close another road near its middle | the middle point, off a bendy road, was blocked too | yes |
| BUG-007 | setting | The "open sources" switch had no effect | the preference was not bound to the setting | no test |
| BUG-009 | display | The status capsule kept an old warning after leaving the map and coming back | its reset timer was removed without a reset | no test |
| BUG-010 | display | The car list called a red-light camera "Hazard" | missing case | test added after the fix |
| PERF-001 | speed | The route was measured again with every repaint of the hazards | a new thread per repaint, and the cache is per thread | yes |

`HazardRouteIndexTest` and `RoadClosuresTest` pinned the old behaviour of BUG-002 and BUG-006 and were changed.

## Second round

On top of the fixes above, for a later version.

| Id | Severity | Problem | Fix | Test |
|---|---|---|---|---|
| BUG-011 | wrong warnings | Average-speed sections warned at their stored point, for DGT the middle, kilometres after the entry and sometimes off the road, so not at all on a route | They warn at the entry, whatever was answered about the camera's side. A camera or another row of the section standing there speaks for both. A driver who joins later is told at the stored point | `CameraSectionTest` |
| BUG-012 | wrong route | A side road could lead a route into the middle of a closed stretch, as only its two ends were blocked | The map engine follows the numbered road from one end to the other and blocks it in the closed direction, which is now read from the feeds. Where it cannot (no number on the way, or the direction of a dual carriageway is unknown), that road is blocked at the two ends. Each closure is read from the maps once, off the UI thread | `road_closure_tests.cpp`, `RoadClosuresTest` |
| BUG-013 | wrong place | A report was placed where the car was at the last tap | It is placed where the car was when the sheet was opened, if that fix was fresh and the sheet was not open for minutes | the choice: `ReportPositionTest` |
| BUG-014 | display | The report and random drive sheets came back empty after a rotation | What was picked is saved with the screen | no test |
| BUG-015 | stale data | After the clock is set back, stored areas and the DGT lists counted as fresh until the old time | A time in the future counts as no time | areas: yes, DGT lists: no |
| BUG-016 | missed warning | A recording of the driver that fails while it plays left silence, and one that fails to start kept its player | The standard phrase is spoken, the player is released | no test |

An independent review of this round found cases in which the first version of BUG-011 kept silent (turning
round near the entry, an "other side" answer, parked near the entry, a camera at the entry that had spoken). They
are fixed and tested. It also stopped the first fix of BUG-012, which guessed points on the straight line between the
ends and could block the open carriageway or a road that crosses.

## Open

- A section without a heading still warns at its stored point to who drives the other way, so a road with a section
  each way can warn twice.
- Live incidents without an end time stay while the phone is offline. A plain expiry would also remove them
  while the feed answers "not changed", so it needs a time of last contact.
- The live DGT setting has no switch on the settings screen.
- "Other side" for a camera applies to both ways of the road (as designed).
- Distances of warnings are always metric: status capsule, car card and speech.

## Checked, no bug found

Closures in the router (`TrafficStash` is cleared after each calculation, `TrafficCache` is locked), extra
routes, route highlights, the missing map and phrase route rows, camera card, legend, self install, car menu,
fuel ranking and prices, JNI of marks, places and round trips, the R8 rule for `onViewportChanged`.

## Not read

`PriceCache` in part, the fuel screens, the parking code, `route_heights.cpp`, `scenic_classifier.cpp`.
Nothing here was tried on a phone or on a drive.
