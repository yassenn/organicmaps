package app.scarpirates.journey

import app.organicmaps.sdk.routing.CarDirection
import app.organicmaps.sdk.routing.LaneInfo
import app.organicmaps.sdk.routing.LaneWay
import app.organicmaps.sdk.routing.RoutingInfo

/**
 * The junction ahead as the picture shows it: [lanes] from left to right, of which [first] to [last] are the ones to
 * take, and the road that leaves on the right or the left with [exitLanes] of them.
 */
data class Junction(
    val lanes: Int,
    val first: Int,
    val last: Int,
    val isRight: Boolean,
    val exitLanes: Int,
    /** The driver takes the road that leaves; else that road is the one to stay away from. */
    val takesExit: Boolean,
) {
    companion object {
        /** From here on the picture is of use: half a minute before the turn on a motorway. */
        const val SHOW_M = 800.0

        /** The turn has been taken, or is too close to look away from the road. */
        const val HIDE_M = 15.0
        private const val MAX_LANES = 8

        /**
         * Null when there is no picture to draw: only for forks and exits with known lanes, where a driver has to be
         * in the right lane early.
         */
        @JvmStatic
        fun of(info: RoutingInfo): Junction? {
            val meters = DriveCards.meters(info.distToTurn)
            if (meters !in HIDE_M..SHOW_M) return null
            return of(info.carDirection, info.lanes ?: return null)
        }

        fun of(direction: CarDirection, lanes: Array<LaneInfo>): Junction? {
            if (lanes.size !in 2..MAX_LANES) return null
            val active = lanes.indices.filter { lanes[it].mActiveLaneWay != LaneWay.None }
            // Lanes to take on both sides of one to avoid are no way a picture could show.
            if (active.isEmpty() || active.last() - active.first() + 1 != active.size) return null
            val isRight = when (direction) {
                CarDirection.ExitHighwayToRight, CarDirection.TurnSlightRight -> true

                CarDirection.ExitHighwayToLeft, CarDirection.TurnSlightLeft -> false

                CarDirection.GoStraight, CarDirection.NoTurn -> return passing(lanes, active)

                else -> return null
            }
            // The lanes to take are not at the side the road leaves from: the map has them wrong.
            if (if (isRight) active.last() != lanes.lastIndex else active.first() != 0) return null
            return Junction(lanes.size, active.first(), active.last(), isRight, active.size, takesExit = true)
        }

        /** Straight on past an exit: its lanes are the ones at one side that do not go straight on. */
        private fun passing(lanes: Array<LaneInfo>, active: List<Int>): Junction? {
            val right = lanes.reversed().takeWhile { lane -> lane.mLaneWays.isNotEmpty() && lane.mLaneWays.all { it in RIGHT } }.size
            val left = lanes.takeWhile { lane -> lane.mLaneWays.isNotEmpty() && lane.mLaneWays.all { it in LEFT } }.size
            // Exits on both sides are too much for one small picture.
            if ((right == 0) == (left == 0)) return null
            val isRight = right > 0
            if (active.any { if (isRight) it >= lanes.size - right else it < left }) return null
            return Junction(lanes.size, active.first(), active.last(), isRight, maxOf(left, right), takesExit = false)
        }

        private val RIGHT = setOf(LaneWay.SlightRight, LaneWay.Right, LaneWay.SharpRight)
        private val LEFT = setOf(LaneWay.SlightLeft, LaneWay.Left, LaneWay.SharpLeft)
    }
}
