package app.scarpirates.nearby

/**
 * Earlier versions shipped a bundled sample file of invented fuel stations and emergency
 * services ("Repsol Madrid, Calle Ejemplo 10") and loaded it into the store on first start.
 * The file is gone; this recognises its rows so they can be deleted from existing installs.
 *
 * Its ids were `osm-<city>-fuel-<n>` and `osm-<city>-sos-<n>`. A real OpenStreetMap id names an
 * object type and a number (`osm-node-123`, `node/123`), so it never has this shape.
 */
object NearbyDemoRows {
    private val DEMO_ID = Regex("^osm-[a-z]+-(fuel|sos)-[0-9]{1,2}$")

    @JvmStatic
    fun isDemoId(id: String?): Boolean = id != null && DEMO_ID.matches(id)

    /** The ids to delete out of [ids]. */
    @JvmStatic
    fun demoIds(ids: Collection<String>): List<String> = ids.filter { isDemoId(it) }
}
