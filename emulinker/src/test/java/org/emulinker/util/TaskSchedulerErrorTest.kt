package org.emulinker.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import org.emulinker.testing.LoggingListener
import org.emulinker.testing.TestLoggingBackend

class TaskSchedulerErrorTest :
  FunSpec({
    extension(LoggingListener())

    test("repeatingTaskKeepsRunningAfterAnError") {
      val scheduler = TaskScheduler()
      val runs = AtomicInteger()
      val done = CountDownLatch(1)

      val future =
        scheduler.scheduleRepeating(period = 10.milliseconds, taskName = "test") {
          if (runs.incrementAndGet() <= 3) {
            throw NoClassDefFoundError("simulated")
          }
          done.countDown()
        }

      try {
        // An Error (not an Exception) used to cancel the task after the first run. Waiting for a
        // 4th non-throwing run proves all three catch/log cycles completed on the single-threaded
        // executor before cancellation, so no stray SEVERE log can leak into later tests.
        done.await(5, TimeUnit.SECONDS).shouldBeTrue()
      } finally {
        future.cancel(false)
        // Drain the single-threaded executor so any in-flight run completes before the test exits.
        scheduler.schedule {}.get(5, TimeUnit.SECONDS)
      }

      runs.get() shouldBeGreaterThanOrEqual 4
      repeat(3) {
        TestLoggingBackend.logs.shouldHaveLoggedMatching(Regex("Exception in scheduled task!"))
      }
    }
  })
