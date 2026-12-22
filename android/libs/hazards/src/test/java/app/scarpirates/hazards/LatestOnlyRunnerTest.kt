package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executor

class LatestOnlyRunnerTest {
  /** Runs queued work only when told to, like a busy background thread. */
  private class ManualExecutor : Executor {
    val queue = ArrayDeque<Runnable>()
    override fun execute(command: Runnable) { queue.addLast(command) }
    fun runAll() { while (queue.isNotEmpty()) queue.removeFirst().run() }
  }

  @Test
  fun runsEachFixWhenIdle() {
    val ex = ManualExecutor()
    val runner = LatestOnlyRunner(ex)
    val ran = mutableListOf<Int>()
    runner.submit { ran.add(1) }
    ex.runAll()
    runner.submit { ran.add(2) }
    ex.runAll()
    assertEquals(listOf(1, 2), ran)
  }

  @Test
  fun skipsFixesThatPiledUpWhileBusy() {
    val ex = ManualExecutor()
    val runner = LatestOnlyRunner(ex)
    val ran = mutableListOf<Int>()
    runner.submit { ran.add(1) }
    runner.submit { ran.add(2) }
    runner.submit { ran.add(3) }
    ex.runAll()
    // Only the newest waiting fix matters to a driver: stale positions are dropped.
    assertEquals(listOf(3), ran)
  }

  @Test
  fun aFailingTaskDoesNotStopLaterOnes() {
    val ex = ManualExecutor()
    val runner = LatestOnlyRunner(ex)
    val ran = mutableListOf<Int>()
    runner.submit { throw IllegalStateException("locked db") }
    try { ex.runAll() } catch (_: IllegalStateException) {}
    runner.submit { ran.add(2) }
    ex.runAll()
    assertEquals(listOf(2), ran)
  }
}
