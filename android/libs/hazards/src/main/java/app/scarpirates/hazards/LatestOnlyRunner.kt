package app.scarpirates.hazards

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs submitted work on [executor], keeping only the newest task that is still waiting: a
 * location fix that piled up behind a slow one is replaced by the next fix instead of queueing.
 * Pair it with a single-thread executor so tasks never overlap.
 */
class LatestOnlyRunner(private val executor: Executor) {
  private val pending = AtomicReference<Runnable?>(null)

  fun submit(task: Runnable) {
    if (pending.getAndSet(task) == null) executor.execute { pending.getAndSet(null)?.run() }
  }
}
