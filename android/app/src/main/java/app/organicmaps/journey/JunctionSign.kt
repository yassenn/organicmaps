package app.organicmaps.journey

import android.content.Context
import app.organicmaps.sdk.routing.CarDirection
import app.organicmaps.sdk.routing.RoutingInfo
import app.organicmaps.sdk.routing.roadshield.RoadShield
import app.organicmaps.sdk.routing.roadshield.RoadShieldInfo
import app.organicmaps.sdk.routing.roadshield.RoadShieldType
import app.organicmaps.sdk.widget.roadshield.DirectionBoardDrawable
import app.organicmaps.sdk.widget.roadshield.DirectionBoardDrawable.Arrow

/** What the board over the junction says for the way to take. */
internal data class JunctionSign(
    val exit: String,
    val roads: List<String>,
    val places: List<String>,
    val arrow: Arrow,
    val isMotorway: Boolean,
) {
    /** They come new with every position, while what they say stays the same. */
    var shields: Array<RoadShield> = emptyArray()
        private set

    fun board(context: Context, country: String, widthPx: Int) =
        DirectionBoardDrawable(context, shields, exit, places, arrow, isBlue(country), country, widthPx)

    /** Where blue numbers are only those of motorways, a fork to one is known by them. */
    internal fun isBlue(country: String) = isMotorway ||
        ((country.startsWith("Spain") || country.startsWith("Morocco")) &&
            shields.any { it.type == RoadShieldType.GenericBlue })

    companion object {
        private const val MAX_PLACES = 2

        /** Null when the map does not know what the board says. */
        fun of(info: RoutingInfo): JunctionSign? =
            of(info.carDirection, info.nextStreet.orEmpty(), info.nextStreetRoadShields)

        internal fun of(direction: CarDirection, street: String, shields: RoadShieldInfo?): JunctionSign? {
            val exit = if (shields?.hasJunctionInfo() == true) {
                street.part(shields.junctionInfoIndexStart, shields.junctionInfoIndexEnd)
            } else {
                ""
            }
            val roads = shields?.targetRoadShields?.takeIf { shields.hasTargetRoadShields() } ?: emptyArray()
            val end = maxOf(
                if (exit.isEmpty()) 0 else shields!!.junctionInfoIndexEnd,
                if (roads.isEmpty()) 0 else shields!!.targetRoadShieldsIndexEnd,
            )
            return of(direction, exit, roads, street.part(end, street.length))
        }

        /** @param rest of the street's text: "> A;B" are places, anything else is the name of the road. */
        internal fun of(direction: CarDirection, exit: String, roads: Array<RoadShield>, rest: String): JunctionSign? {
            val places = rest.trimStart(' ', ':', '>').split(';', ',').map(String::trim).filter(String::isNotEmpty)
            if (exit.isEmpty() && roads.isEmpty() && places.isEmpty()) return null
            val arrow = when (direction) {
                CarDirection.ExitHighwayToRight, CarDirection.TurnSlightRight -> Arrow.SLIGHT_RIGHT
                CarDirection.ExitHighwayToLeft, CarDirection.TurnSlightLeft -> Arrow.SLIGHT_LEFT
                else -> Arrow.STRAIGHT
            }
            val isMotorway = direction == CarDirection.ExitHighwayToRight || direction == CarDirection.ExitHighwayToLeft ||
                exit.isNotEmpty()
            return JunctionSign(exit, roads.map { it.text }, places.take(MAX_PLACES), arrow, isMotorway)
                .also { it.shields = roads }
        }

        /** The engine counts whole characters. */
        private fun String.part(from: Int, to: Int): String {
            val count = codePointCount(0, length)
            val start = offsetByCodePoints(0, from.coerceIn(0, count))
            return substring(start, offsetByCodePoints(0, to.coerceIn(from.coerceIn(0, count), count)))
        }
    }
}
