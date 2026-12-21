# scarhazards

Rust code of the hazards library: the nearest-route-segment search behind
`HazardRouteFilter.filter` (`HazardRouteNative.kt` is the Kotlin side).

Gradle builds it with the app (`cargoBuildHazards`) and runs its tests with the module's unit
tests (`cargoTestHazards`). One-time setup:

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk
```

`-PnoRust` builds the app without the library; the filter then runs in Kotlin with the same
results, about 70x slower on a long route.

Measured on a Galaxy S25, Madrid-Barcelona route (8231 points), 514 cameras in the route box:
Kotlin loop 157-188 ms, this library about 2 ms. Most of that is the chunk pruning in
`geo.rs`, not the language: the plain loop ported to Rust takes about 43 ms.
