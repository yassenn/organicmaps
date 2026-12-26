package app.organicmaps.util

import app.organicmaps.BuildConfig

/** The version of the installed build, as shown on the loading screen and on the map. */
object BuildVersion {
    // The name made by tools/unix/version.sh, "yyyy.MM.dd-N", with an optional flavour suffix.
    private val NAME = Regex("""\d\d(\d\d)\.(\d\d)\.(\d\d)-(\d+)(?!\d).*""")

    @JvmStatic
    fun label(): String = format(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    /** The name alone when it already says which build this is, otherwise the name and the code. */
    @JvmStatic
    fun format(name: String, code: Int): String = if (codeOf(name) == code.toString()) name else "$name ($code)"

    /** The version code that belongs to [name] (yyMMddNN), or null when the name has another form. */
    private fun codeOf(name: String): String? = NAME.matchEntire(name)?.destructured?.let { (year, month, day, count) ->
        year + month + day + count.padStart(2, '0')
    }
}
