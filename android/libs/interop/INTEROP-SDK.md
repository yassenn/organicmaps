# Interop SDK automation surface (SCA-149 wave 2)

Clean-room, **our own** third-party automation surface for the map app. It exposes the ability to
open a route, run a search and show a point to other apps on the device — the capability Waze
exposes to third parties — **without impersonating Waze**.

Everything is declared under `app.scarpirates.interop`. No `com.waze.*` component, action, class or
endpoint is declared, bound or contacted. No Waze code, assets, strings or resources are used.

## Component contract

| Item | Value |
| --- | --- |
| Service class | `app.scarpirates.interop.SdkService` |
| Bind action | `app.scarpirates.interop.action.BIND_SDK` |
| Interface | `app.scarpirates.interop.ISdkService` (AIDL, `src/main/aidl/app/scarpirates/interop/ISdkService.aidl`) |
| Guard permission | `app.scarpirates.interop.permission.BIND_SDK_SERVICE` |
| Contract version | `SdkContract.API_VERSION` (currently `1`) |

### Methods

| Method | Capability | Result |
| --- | --- | --- |
| `getApiVersion()` | capability negotiation | contract version |
| `openRoute(originLat, originLon, destLat, destLon, destinationName)` | open a route between two points | `STATUS_*` |
| `openRouteFromCurrentLocation(destLat, destLon, destinationName)` | open a route from the user's position | `STATUS_*` |
| `search(query)` | run a free-text search | `STATUS_*` |
| `showPoint(lat, lon, name)` | show a point on the map | `STATUS_*` |

Result codes: `STATUS_OK = 0`, `STATUS_INVALID_ARGUMENTS = 1`. Bad input is reported as a code, never
thrown across the Binder boundary.

Requests are translated into the app's own `om://` API URL grammar and opened through the existing
deep-link path (`app.organicmaps.intent.Factory.UrlProcessor`), so this surface reuses the app's
normal routing/search/rendering and **works fully offline** — it never performs network I/O.

## Mapping from the Waze teardown (SCA-138 §4.2) — reference only

The Waze build exposes a bound SDK service to third parties. We provide the equivalent *capability*
under our own namespace. The left column is documented for parity tracking only; we do not declare
or bind any `com.waze.*` identifier.

| Waze component (reference, SCA-138 §4.2) | Ours |
| --- | --- |
| `com.waze.sdk.SdkService` | `app.scarpirates.interop.SdkService` |
| `com.waze.sdk.AIDLService` | `ISdkService` (single AIDL interface; no Waze method names reused) |
| `com.waze.sdk.BoundService` | same bound service, action `app.scarpirates.interop.action.BIND_SDK` |
| Waze "open route / set destination" call | `openRoute` / `openRouteFromCurrentLocation` |
| Waze "search" call | `search` |
| Waze "show on map" call | `showPoint` |

**Strict wire-compatibility with existing `com.waze.sdk.*` clients is NOT provided and must not be
assumed.** Reproducing the Waze identifiers would be SDK-squatting / deceptive and a Play-policy
risk; it is an owner (legal + Play) decision, out of scope here.

## Trust model / guard

The service is guarded by `app.scarpirates.interop.permission.BIND_SDK_SERVICE`, declared with the
default `normal` protection level so an ordinary third-party app can request it. This is a small
blast-radius surface: the only thing a holder can do is ask the app to open a route/search/point for
the user — no data is read, no location is returned, and nothing is charged. If the owner later wants
to restrict callers to a known signing certificate, raise the protection level to `signature` (single
line in `android/libs/interop/src/main/AndroidManifest.xml`) — clients then have to be signed with
the same key.

## Client snippet (Kotlin)

```kotlin
// AndroidManifest.xml of the CLIENT app:
//   <uses-permission android:name="app.scarpirates.interop.permission.BIND_SDK_SERVICE"/>

private var service: ISdkService? = null

private val connection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val sdk = ISdkService.Stub.asInterface(binder)
        service = sdk
        if (sdk.apiVersion >= 1) {
            // Open a route from my location to the Eiffel Tower:
            sdk.openRouteFromCurrentLocation(48.8584, 2.2945, "Eiffel Tower")
            // Or with an explicit origin:
            sdk.openRoute(51.5074, -0.1278, 48.8584, 2.2945, "Eiffel Tower")
            // A search:
            sdk.search("fuel")
            // A plain point:
            sdk.showPoint(48.8584, 2.2945, "Eiffel Tower")
        }
    }

    override fun onServiceDisconnected(name: ComponentName) { service = null }
}

fun bind(context: Context) {
    val intent = Intent(SdkContract.ACTION_BIND_SDK).setPackage(context.packageName /* app id */)
    context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
}
```

## Client snippet (Java)

```java
Intent intent = new Intent("app.scarpirates.interop.action.BIND_SDK");
intent.setPackage("app.scarpirates.hazardmaps"); // our app id
bindService(intent, new ServiceConnection() {
  @Override public void onServiceConnected(ComponentName name, IBinder binder) {
    ISdkService sdk = ISdkService.Stub.asInterface(binder);
    try {
      int status = sdk.openRouteFromCurrentLocation(48.8584, 2.2945, "Eiffel Tower");
    } catch (RemoteException e) { /* service died */ }
  }
  @Override public void onServiceDisconnected(ComponentName name) {}
}, Context.BIND_AUTO_CREATE);
```

Resolving the service package: the app id is flavour-dependent (`app.scarpirates.hazardmaps`). A
client should query for the bind action rather than hard-code the package:
`getPackageManager().queryIntentServices(new Intent(ACTION_BIND_SDK), 0)`.

## Tests

`android/libs/interop/src/test/java/app/scarpirates/interop/SdkRequestHandlerTest.kt` covers each
capability (route, route-from-current-location, search, point) plus argument validation, on the JVM:

```bash
cd android && ./gradlew :libs:interop:testDebugUnitTest --console=plain
```