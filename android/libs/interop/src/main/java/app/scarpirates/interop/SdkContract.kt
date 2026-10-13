package app.scarpirates.interop

/**
 * Public constants of the clean-room automation surface (SCA-149 wave 2).
 *
 * Everything here is OURS: the component names live under `app.scarpirates.interop`, never under
 * `com.waze.*`. The Waze components this replaces are listed as *references* only in
 * `android/libs/interop/INTEROP-SDK.md`; no Waze identifier is declared, bound, or contacted.
 */
object SdkContract {
    /**
     * Version of the bound-service contract. Bump on any wire-visible change so a client can
     * refuse to talk to an older/newer service instead of misinterpreting a result code.
     */
    const val API_VERSION: Int = 1

    /** The exported service component third-party clients bind to. */
    const val SERVICE_CLASS: String = "app.scarpirates.interop.SdkService"

    /** Intent action used to bind the service. */
    const val ACTION_BIND_SDK: String = "app.scarpirates.interop.action.BIND_SDK"

    /**
     * Signature-less guard permission a client must hold to bind [SERVICE_CLASS]. Declared by this
     * app; a client requests it with `<uses-permission>`. See INTEROP-SDK.md for the trust model.
     */
    const val PERMISSION_BIND_SDK_SERVICE: String = "app.scarpirates.interop.permission.BIND_SDK_SERVICE"

    // Result codes returned by every ISdkService method.
    const val STATUS_OK: Int = 0
    const val STATUS_INVALID_ARGUMENTS: Int = 1
}