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
        (listOf(HEADER) + numbers + listOf(habits.nickname?.name ?: NONE, habits.seen?.name ?: NONE, END))
            .joinToString("\n")
    }

    private fun parse(text: String): DrivingHabits? {
        val lines = text.lines()
        if (lines.size != 12 || lines.first() != HEADER || lines.last() != END) return null
        val n = lines.subList(1, 9).map { line ->
            line.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: return null
        }
        val (nickname, seen) = lines.subList(9, 11).map { line ->
            if (line == NONE) null else Nickname.entries.find { it.name == line } ?: return null
        }
        return DrivingHabits(HabitTotals(n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]), nickname, seen)
    }

    private companion object {
        /** Another number is another content: such a file is a fresh start. */
        const val HEADER = "driving-habits 2"
        const val NONE = "-"
        const val END = "end"
    }
}
