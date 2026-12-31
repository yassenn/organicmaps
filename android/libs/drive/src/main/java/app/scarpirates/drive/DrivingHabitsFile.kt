package app.scarpirates.drive

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Keeps [DrivingHabits] in one small text file. Not for the main thread. */
class DrivingHabitsFile(private val file: File) {
    private val unfinished = File(file.path + ".tmp")

    /** A missing or damaged file is a fresh start. */
    fun read(): DrivingHabits = try {
        parse(file.readText())
    } catch (_: IOException) {
        null
    } ?: DrivingHabits()

    /** The old content stays until the new one is complete. A full disk loses a minute of learning, not the app. */
    fun write(habits: DrivingHabits) {
        try {
            FileOutputStream(unfinished).use {
                it.write(format(habits).toByteArray())
                it.fd.sync()
            }
            unfinished.renameTo(file)
        } catch (_: IOException) {
            unfinished.delete()
        }
    }

    fun delete() {
        unfinished.delete()
        file.delete()
    }

    private fun format(habits: DrivingHabits): String = with(habits.totals) {
        val numbers = listOf(countedKm, km, brakes, corners, launches, limitS, speedingS, drivingS)
        val names = listOf(habits.nickname, habits.seen, habits.seenInCar).map { it?.name ?: NONE }
        (listOf(HEADER) + numbers + names + END).joinToString("\n")
    }

    private fun parse(text: String): DrivingHabits? {
        val lines = text.lines()
        val names = when (lines.first()) {
            HEADER -> 3
            HEADER_WITHOUT_CAR -> 2
            else -> return null
        }
        if (lines.size != 1 + NUMBERS + names + 1 || lines.last() != END) return null
        val n = lines.subList(1, 1 + NUMBERS).map { line ->
            line.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        }
        val (nickname, seen, seenInCar) = lines.subList(1 + NUMBERS, lines.size - 1).map { line ->
            if (line == NONE) null else Nickname.entries.find { it.name == line } ?: return null
        } + null // the older file has no seenInCar: nothing has been shown there
        return DrivingHabits(HabitTotals(n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]), nickname, seen, seenInCar)
    }

    private companion object {
        /** Another number is another content. Older ones must be read too: it is what he has driven for. */
        const val HEADER = "driving-habits 3"

        /** The same without the last name, [DrivingHabits.seenInCar]. */
        const val HEADER_WITHOUT_CAR = "driving-habits 2"
        const val NUMBERS = 8
        const val NONE = "-"
        const val END = "end"
    }
}
