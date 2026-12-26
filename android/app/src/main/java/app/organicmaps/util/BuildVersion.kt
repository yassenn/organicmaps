package app.organicmaps.util

import app.organicmaps.BuildConfig

/** The version of the installed build, as shown on the loading screen and on the map. */
object BuildVersion {
    @JvmStatic
    fun label(): String = format(BuildConfig.VERSION_NAME, BuildConfig.GIT_HASH)

    /** The name is a date and a count of commits, which two branches can share, so the commit is added. */
    @JvmStatic
    fun format(name: String, gitHash: String): String = "$name · $gitHash"
}
