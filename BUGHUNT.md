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

## Open

- Average-speed sections warn at their stored point, which can be far from the entry. In nearly all of them
  another camera row stands near the entry.
- Live incidents without an end time stay while the phone is offline. The live DGT setting has no switch.
- "Other side" for a camera applies to both ways of the road (as designed).
- A report takes the position of the final tap, some seconds after the sheet was opened.
- The report and random drive sheets are empty after a rotation.
- `VoicePromptPlayer.playFile` does not release its player after an error.
- Distances in the status capsule and on the car card are always metric.
- After the clock is set back, stored areas count as fresh until the old time is reached.

## Checked, no bug found

Closures in the router (`TrafficStash` is cleared after each calculation, `TrafficCache` is locked), extra
routes, route highlights, the missing map and phrase route rows, camera card, legend, self install, car menu,
fuel ranking and prices, JNI of marks, places and round trips, the R8 rule for `onViewportChanged`.

## Not read

`PriceCache` in part, the fuel screens, the parking code, `route_heights.cpp`, `scenic_classifier.cpp`.
Nothing here was tried on a phone or on a drive.
