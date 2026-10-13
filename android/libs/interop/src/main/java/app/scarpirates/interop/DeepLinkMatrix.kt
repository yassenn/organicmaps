package app.scarpirates.interop

/**
 * The inbound interop surface we deliberately support, as data — the SCA-149 deep-link matrix in
 * code form. Kept alongside [WazeInterop] so the QA checklist and the implementation cannot drift.
 *
 * `autoVerify` is intentionally **false** for every entry: we do not control `waze.com` and must not
 * claim App-Link ownership of its hosts (SCA-149 plan §2.2).
 */
object DeepLinkMatrix {
    data class Entry(
        val scheme: String,
        val hosts: List<String>,
        val kind: Kind,
        val example: String,
        val normalized: String,
    )

    enum class Kind { SEARCH, VIEW, ROUTE }

    val entries: List<Entry> = listOf(
        Entry("waze", emptyList(), Kind.SEARCH, "waze://?q=coffee", "om://search?query=coffee"),
        Entry("waze", emptyList(), Kind.VIEW, "waze://?ll=48.8584,2.2945", "om://map?ll=48.8584,2.2945&z=16"),
        Entry(
            "waze",
            emptyList(),
            Kind.ROUTE,
            "waze://?ll=48.8584,2.2945&navigate=yes",
            "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle",
        ),
        Entry("google.navigation", emptyList(), Kind.ROUTE, "google.navigation:q=48.8584,2.2945",
              "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle"),
        Entry("google.navigation", emptyList(), Kind.SEARCH, "google.navigation:q=Eiffel+Tower",
              "om://search?query=Eiffel%20Tower"),
        Entry("google.maps", emptyList(), Kind.ROUTE, "google.maps:?daddr=48.8584,2.2945",
              "om://route?sll=0,0&saddr=&dll=48.8584,2.2945&daddr=&type=vehicle"),
        Entry("https", listOf("waze.com", "www.waze.com", "beta.waze.com"), Kind.VIEW,
              "https://www.waze.com/ul?ll=48.8584,2.2945", "om://map?ll=48.8584,2.2945&z=16"),
    )
}
