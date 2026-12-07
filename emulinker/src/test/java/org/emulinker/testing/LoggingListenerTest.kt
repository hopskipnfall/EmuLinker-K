package org.emulinker.testing

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.test.TestResult
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.string.shouldContain
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

class LoggingListenerTest :
  FunSpec({
    val listener = LoggingListener()

    afterEach { TestLoggingBackend.logs.clear() }

    test("afterEach fails when a passing test leaves unexpected logs") {
      listener.beforeEach(testCase)
      TestLoggingBackend.logs.add("test.Logger", "unexpected warning")

      val error =
        shouldThrow<AssertionError> {
          listener.afterEach(testCase, TestResult.Success(Duration.ZERO))
        }

      error.message shouldContain "Found unexpected log messages"
      TestLoggingBackend.logs.snapshot().shouldBeEmpty()
    }

    test("afterEach passes when all logs from a passing test were matched") {
      listener.beforeEach(testCase)
      TestLoggingBackend.logs.add("test.Logger", "expected warning")
      TestLoggingBackend.logs.shouldHaveLoggedMatching(Regex("expected warning"))

      listener.afterEach(testCase, TestResult.Success(Duration.ZERO))
      TestLoggingBackend.logs.snapshot().shouldBeEmpty()
    }

    test("afterEach does not mask an existing test failure") {
      listener.beforeEach(testCase)
      TestLoggingBackend.logs.add("test.Logger", "warning logged by failing test")

      listener.afterEach(
        testCase,
        TestResult.Failure(Duration.ZERO, AssertionError("actual failure")),
      )
      TestLoggingBackend.logs.snapshot().shouldBeEmpty()
    }

    test("afterEach does not mask an existing test error") {
      listener.beforeEach(testCase)
      TestLoggingBackend.logs.add("test.Logger", "warning logged by erroring test")

      listener.afterEach(
        testCase,
        TestResult.Error(Duration.ZERO, RuntimeException("actual error")),
      )
      TestLoggingBackend.logs.snapshot().shouldBeEmpty()
    }

    test("afterEach does not throw on an ignored test") {
      listener.beforeEach(testCase)
      TestLoggingBackend.logs.add("test.Logger", "warning logged before ignore")

      listener.afterEach(testCase, TestResult.Ignored("skipped"))
      TestLoggingBackend.logs.snapshot().shouldBeEmpty()
    }

    test("LogCollection supports concurrent writes and snapshots safely") {
      val logs = LogCollection()
      val writerCount = 4
      val entriesPerWriter = 250
      val start = CountDownLatch(1)
      val writersDone = CountDownLatch(writerCount)
      val done = AtomicBoolean(false)
      val pool = Executors.newFixedThreadPool(writerCount + 1)

      try {
        val readerFuture = pool.submit {
          start.await(5, TimeUnit.SECONDS)
          while (!done.get()) {
            logs.snapshot().forEach { it.second.length }
          }
        }

        val writerFutures =
          List(writerCount) { writerId ->
            pool.submit {
              try {
                start.await(5, TimeUnit.SECONDS)
                repeat(entriesPerWriter) { i -> logs.add("writer-$writerId", "msg-$writerId-$i") }
              } finally {
                writersDone.countDown()
              }
            }
          }

        start.countDown()
        writersDone.await(5, TimeUnit.SECONDS).shouldBeTrue()
        done.set(true)

        writerFutures.forEach { it.get(5, TimeUnit.SECONDS) }
        readerFuture.get(5, TimeUnit.SECONDS)
      } finally {
        done.set(true)
        pool.shutdownNow()
      }

      logs.snapshot() shouldHaveSize (writerCount * entriesPerWriter)
    }
  })
