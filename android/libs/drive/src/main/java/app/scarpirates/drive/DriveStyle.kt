package app.scarpirates.drive

/**
 * The drive flavours the Random Drive screen offers. The [nativeValue] mirrors the routing engine's
 * `routing::drivestyle::DriveStyle` enum (0 = Normal is not offered here; the plain route is what
 * the app already builds).
 */
enum class DriveStyle(val nativeValue: Int) {
  FUN(1),
  RELAXING(2),
}
