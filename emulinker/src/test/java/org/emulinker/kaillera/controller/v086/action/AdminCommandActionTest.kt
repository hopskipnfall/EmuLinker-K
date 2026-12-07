package org.emulinker.kaillera.controller.v086.action

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withTests
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.emulinker.kaillera.access.AccessManager
import org.emulinker.kaillera.controller.v086.V086ClientHandler
import org.emulinker.kaillera.controller.v086.V086Controller
import org.emulinker.kaillera.controller.v086.protocol.ChatRequest
import org.emulinker.kaillera.model.KailleraServer
import org.emulinker.kaillera.model.KailleraUser
import org.emulinker.kaillera.model.exception.ActionException
import org.emulinker.kaillera.model.impl.Trivia
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class AdminCommandActionTest :
  FunSpec({
    val noDns: (String) -> InetAddress = { host -> error("Unexpected DNS lookup for: $host") }

    fun mockUser(id: Int, name: String, ip: String): KailleraUser = mock {
      on { this.id } doReturn id
      on { this.name } doReturn name
      on { connectSocketAddress } doReturn InetSocketAddress(InetAddress.getByName(ip), 27000)
    }

    fun mockServer(vararg users: KailleraUser): KailleraServer {
      val map = ConcurrentHashMap(users.associateBy { it.id })
      return mock {
        on { getUser(any()) } doAnswer { inv -> map[inv.getArgument<Int>(0)] }
        on { usersMap } doReturn map
      }
    }

    context("resolveTarget") {
      val userAddress = InetAddress.getByName("10.1.2.3")
      val user = mockUser(id = 5, name = "Bob", ip = "10.1.2.3")
      val colonUser1 = mockUser(id = 10, name = "player:1", ip = "10.1.2.10")
      val colonUser2 = mockUser(id = 11, name = "Team:Bob", ip = "10.1.2.11")
      val numericNickUser = mockUser(id = 3, name = "123", ip = "10.1.2.123")
      val server = mockServer(user, colonUser1, colonUser2, numericNickUser)

      test("number is a user ID, not an IP address") {
        // InetAddress.getByName("5") is 0.0.0.5, which previously hid the user with ID 5.
        val (address, name) = AdminCommandAction.resolveTarget("5", server, noDns)

        address shouldBe userAddress
        name shouldBe "Bob"
      }

      test("unknown user ID fails") {
        shouldThrow<ActionException> { AdminCommandAction.resolveTarget("7", server, noDns) }
      }

      test("IP literal is used directly") {
        val (address, name) = AdminCommandAction.resolveTarget("192.168.0.9", server, noDns)

        address shouldBe InetAddress.getByName("192.168.0.9")
        name.shouldBeNull()
      }

      test("user name matches ignoring case") {
        val (address, name) = AdminCommandAction.resolveTarget("bOb", server, noDns)

        address shouldBe userAddress
        name shouldBe "Bob"
      }

      context("nicknames containing colons starting with non-hex characters resolve without DNS") {
        withTests(mapOf("player:1" to colonUser1, "Team:Bob" to colonUser2)) { expected ->
          val (address, name) = AdminCommandAction.resolveTarget(expected.name!!, server, noDns)

          address shouldBe expected.connectSocketAddress.address
          name shouldBe expected.name
        }

        test("case-insensitive colon nickname resolves without DNS") {
          val (address, name) = AdminCommandAction.resolveTarget("team:bob", server, noDns)

          address shouldBe colonUser2.connectSocketAddress.address
          name shouldBe "Team:Bob"
        }
      }

      test("unknown target containing colon fails without triggering DNS") {
        shouldThrow<ActionException> {
          AdminCommandAction.resolveTarget("player:99", server, noDns)
        }
      }

      context("IPv6 literals resolve directly without DNS") {
        withTests("::1", "2001:db8::1", "[::1]") { literal ->
          val (address, name) = AdminCommandAction.resolveTarget(literal, server, noDns)

          address shouldBe InetAddress.getByName(literal)
          name.shouldBeNull()
        }
      }

      test("connected user with purely numeric nickname resolves when no user has that ID") {
        val (address, name) = AdminCommandAction.resolveTarget("123", server, noDns)

        address shouldBe numericNickUser.connectSocketAddress.address
        name shouldBe "123"
      }

      context("unknown numeric targets fail instead of resolving as IPv4 integers") {
        withTests("999", "3000000000") { numericTarget ->
          shouldThrow<ActionException> {
            AdminCommandAction.resolveTarget(numericTarget, server, noDns)
          }
        }
      }

      test("user ID takes precedence over matching numeric nickname") {
        val userWithId123 = mockUser(id = 123, name = "Alice", ip = "10.1.2.200")
        val serverWithCollision = mockServer(numericNickUser, userWithId123)

        val (address, name) = AdminCommandAction.resolveTarget("123", serverWithCollision, noDns)

        address shouldBe userWithId123.connectSocketAddress.address
        name shouldBe "Alice"
      }

      test("IP literal takes precedence over matching nickname") {
        val ipNickUser = mockUser(id = 20, name = "192.168.0.9", ip = "10.9.9.9")
        val serverWithIpNick = mockServer(ipNickUser)

        val (address, name) =
          AdminCommandAction.resolveTarget("192.168.0.9", serverWithIpNick, noDns)

        address shouldBe InetAddress.getByName("192.168.0.9")
        name.shouldBeNull()
      }

      context("dotted-numeric targets fail without triggering DNS") {
        withTests("127.1", "1.2.3", "999.999.999.999", "127.1.") { dottedNumeric ->
          shouldThrow<ActionException> {
            AdminCommandAction.resolveTarget(dottedNumeric, server, noDns)
          }
        }
      }

      context("offline nicknames with non-hostname characters fail without triggering DNS") {
        withTests(
          "[CLAN]Bob",
          "Bob_1",
          "Player#1",
          "-3000000000",
          "foo bar",
          ".",
          "..",
          ".example.com",
          "example..com",
          "host..",
          "-host.com",
          "host-.com",
        ) { invalidHostname ->
          shouldThrow<ActionException> {
            AdminCommandAction.resolveTarget(invalidHostname, server, noDns)
          }
        }

        withTests(
          mapOf(
            "label over 63 chars" to "${"a".repeat(64)}.com",
            "hostname over 253 chars" to "${"${"a".repeat(63)}.".repeat(4)}com",
          )
        ) { overlongHostname ->
          shouldThrow<ActionException> {
            AdminCommandAction.resolveTarget(overlongHostname, server, noDns)
          }
        }
      }

      context("single-label names fail without triggering DNS") {
        val offlineServer = mockServer()
        withTests("bob", "player1", "Mario-64", "localhost", "host.") { singleLabel ->
          shouldThrow<ActionException> {
            AdminCommandAction.resolveTarget(singleLabel, offlineServer, noDns)
          }
        }
      }

      context("hostname fallback is still used for valid multi-label hostnames") {
        val expected = InetAddress.getByName("203.0.113.5")
        withTests("example.com", "my-host.example.com", "sub1.foo.org", "example.com.") { hostname
          ->
          val (address, name) =
            AdminCommandAction.resolveTarget(hostname, server) { host ->
              host shouldBe hostname
              expected
            }

          address shouldBe expected
          name.shouldBeNull()
        }
      }
    }

    context("trivia lifecycle commands") {
      fun buildTriviaFixture(): Triple<KailleraServer, V086ClientHandler, MutableList<String>> {
        val adminIp = InetAddress.getByName("127.0.0.1")
        val adminUser = mockUser(id = 1, name = "Admin", ip = "127.0.0.1")
        val accessManager: AccessManager = mock {
          on { getAccess(adminIp) } doReturn AccessManager.ACCESS_ADMIN
        }

        var triviaRef: Trivia? = null
        var triviaThreadRef: Thread? = null
        var switchTriviaRef = false
        val events = CopyOnWriteArrayList<String>()

        val server: KailleraServer = mock {
          on { this.accessManager } doReturn accessManager
          on { trivia } doAnswer { triviaRef }
          on { trivia = anyOrNull() } doAnswer { triviaRef = it.getArgument(0) }
          on { triviaThread } doAnswer { triviaThreadRef }
          on { triviaThread = anyOrNull() } doAnswer { triviaThreadRef = it.getArgument(0) }
          on { switchTrivia } doAnswer { switchTriviaRef }
          on { switchTrivia = any() } doAnswer { switchTriviaRef = it.getArgument(0) }
          on { announce(any(), any(), anyOrNull()) } doAnswer
            { inv ->
              events += "announce:${inv.getArgument<String>(0)}"
            }
        }
        val controller: V086Controller = mock { on { this.server } doReturn server }
        val clientHandler: V086ClientHandler = mock {
          on { this.controller } doReturn controller
          on { user } doReturn adminUser
          on { connectRemoteSocketAddress } doReturn InetSocketAddress(adminIp, 27000)
        }
        return Triple(server, clientHandler, events)
      }

      test("/triviareset stops and joins the previous trivia thread before saving and resetting") {
        val (server, clientHandler, events) = buildTriviaFixture()
        val started = CountDownLatch(1)
        val stopRequested = AtomicBoolean(false)
        val exited = AtomicBoolean(false)
        val oldThread = Thread {
          started.countDown()
          while (!stopRequested.get()) {
            Thread.onSpinWait()
          }
          Thread.sleep(25)
          exited.set(true)
          events += "oldThreadExited"
        }
          .apply { start() }

        try {
          started.await(1, TimeUnit.SECONDS).shouldBeTrue()

          val oldTrivia: Trivia = mock {
            on { stop() } doAnswer
              {
                events += "stop"
                stopRequested.set(true)
              }
            on { saveScores(true) } doAnswer
              {
                exited.get().shouldBeTrue()
                events += "saveScores"
              }
          }
          val replacementTrivia: Trivia = mock()
          server.trivia = oldTrivia
          server.triviaThread = oldThread
          server.switchTrivia = true

          AdminCommandAction()
            .processTrivia(
              "/triviareset",
              server,
              clientHandler.user,
              clientHandler,
              triviaFactory = { replacementTrivia },
            )

          oldThread.isAlive.shouldBeFalse()
          exited.get().shouldBeTrue()
          server.trivia shouldBe replacementTrivia
          server.triviaThread shouldNotBeSameInstanceAs oldThread
          events shouldContainInOrder
            listOf(
              "stop",
              "oldThreadExited",
              "saveScores",
              "announce:<Trivia> SupraTrivia has been reset!",
            )
        } finally {
          stopRequested.set(true)
          server.trivia?.stop()
          server.triviaThread?.join(1_000)
          oldThread.join(1_000)
        }
      }

      test("/triviareset aborts when the previous trivia thread times out and succeeds on retry") {
        val (server, clientHandler, events) = buildTriviaFixture()
        val started = CountDownLatch(1)
        val allowExit = CountDownLatch(1)
        val oldThread = Thread {
          started.countDown()
          allowExit.await(5, TimeUnit.SECONDS)
        }
          .apply { start() }

        try {
          started.await(1, TimeUnit.SECONDS).shouldBeTrue()

          val oldTrivia: Trivia = mock {
            on { stop() } doAnswer { events += "stop" }
            on { saveScores(any()) } doAnswer
              { inv ->
                events += "saveScores(${inv.getArgument<Boolean>(0)})"
              }
          }
          val replacementTrivia: Trivia = mock()
          val replacementCreated = AtomicBoolean(false)
          server.trivia = oldTrivia
          server.triviaThread = oldThread
          server.switchTrivia = true

          val error =
            shouldThrow<ActionException> {
              AdminCommandAction()
                .processTrivia(
                  "/triviareset",
                  server,
                  clientHandler.user,
                  clientHandler,
                  triviaFactory = {
                    replacementCreated.set(true)
                    replacementTrivia
                  },
                  stopTimeoutMs = 50L,
                )
            }

          error.message shouldBe "Previous trivia is still stopping, try again."
          oldThread.isAlive.shouldBeTrue()
          replacementCreated.get().shouldBeFalse()
          server.trivia shouldBeSameInstanceAs oldTrivia
          server.triviaThread shouldBeSameInstanceAs oldThread
          server.switchTrivia.shouldBeTrue()
          events shouldContainExactly listOf("stop")

          allowExit.countDown()
          oldThread.join(1_000)
          oldThread.isAlive.shouldBeFalse()

          AdminCommandAction()
            .processTrivia(
              "/triviareset",
              server,
              clientHandler.user,
              clientHandler,
              triviaFactory = {
                replacementCreated.set(true)
                replacementTrivia
              },
              stopTimeoutMs = 50L,
            )

          replacementCreated.get().shouldBeTrue()
          server.trivia shouldBeSameInstanceAs replacementTrivia
          server.triviaThread shouldNotBeSameInstanceAs oldThread
          events shouldContainExactly
            listOf(
              "stop",
              "stop",
              "saveScores(true)",
              "announce:<Trivia> SupraTrivia has been reset!",
            )
        } finally {
          allowExit.countDown()
          server.trivia?.stop()
          server.triviaThread?.join(1_000)
          oldThread.join(1_000)
        }
      }

      test("/triviaoff stops and joins the trivia thread before saving scores and clearing state") {
        val (server, clientHandler, events) = buildTriviaFixture()
        val started = CountDownLatch(1)
        val stopRequested = AtomicBoolean(false)
        val exited = AtomicBoolean(false)
        val oldThread = Thread {
          started.countDown()
          while (!stopRequested.get()) {
            Thread.onSpinWait()
          }
          Thread.sleep(25)
          exited.set(true)
          events += "oldThreadExited"
        }
          .apply { start() }

        try {
          started.await(1, TimeUnit.SECONDS).shouldBeTrue()

          val oldTrivia: Trivia = mock {
            on { stop() } doAnswer
              {
                events += "stop"
                stopRequested.set(true)
              }
            on { saveScores(false) } doAnswer
              {
                exited.get().shouldBeTrue()
                events += "saveScores"
              }
          }
          server.trivia = oldTrivia
          server.triviaThread = oldThread
          server.switchTrivia = true

          AdminCommandAction().performAction(ChatRequest(0, "/triviaoff"), clientHandler)

          oldThread.isAlive.shouldBeFalse()
          exited.get().shouldBeTrue()
          server.trivia.shouldBeNull()
          server.triviaThread.shouldBeNull()
          server.switchTrivia.shouldBeFalse()
          events shouldContainInOrder
            listOf(
              "stop",
              "oldThreadExited",
              "saveScores",
              "announce:SupraTrivia has been stopped!",
            )
        } finally {
          stopRequested.set(true)
          oldThread.join(1_000)
        }
      }

      test("/triviaoff skips saveScores when trivia was not running") {
        val (server, clientHandler, events) = buildTriviaFixture()
        val oldTrivia: Trivia = mock {
          on { stop() } doAnswer { events += "stop" }
          on { saveScores(any()) } doAnswer { events += "saveScores" }
        }
        server.trivia = oldTrivia
        server.triviaThread = null
        server.switchTrivia = false

        AdminCommandAction().performAction(ChatRequest(0, "/triviaoff"), clientHandler)

        server.trivia.shouldBeNull()
        server.triviaThread.shouldBeNull()
        server.switchTrivia.shouldBeFalse()
        events shouldContainInOrder listOf("stop", "announce:SupraTrivia has been stopped!")
        events.shouldNotContain("saveScores")
      }

      test("/triviaoff aborts when the trivia thread times out and succeeds on retry") {
        val (server, clientHandler, events) = buildTriviaFixture()
        val started = CountDownLatch(1)
        val allowExit = CountDownLatch(1)
        val oldThread = Thread {
          started.countDown()
          allowExit.await(5, TimeUnit.SECONDS)
        }
          .apply { start() }

        try {
          started.await(1, TimeUnit.SECONDS).shouldBeTrue()

          val oldTrivia: Trivia = mock {
            on { stop() } doAnswer { events += "stop" }
            on { saveScores(any()) } doAnswer
              { inv ->
                events += "saveScores(${inv.getArgument<Boolean>(0)})"
              }
          }
          server.trivia = oldTrivia
          server.triviaThread = oldThread
          server.switchTrivia = true

          val error =
            shouldThrow<ActionException> {
              AdminCommandAction()
                .processTrivia(
                  "/triviaoff",
                  server,
                  clientHandler.user,
                  clientHandler,
                  stopTimeoutMs = 50L,
                )
            }

          error.message shouldBe "Previous trivia is still stopping, try again."
          oldThread.isAlive.shouldBeTrue()
          server.trivia shouldBeSameInstanceAs oldTrivia
          server.triviaThread shouldBeSameInstanceAs oldThread
          server.switchTrivia.shouldBeTrue()
          events shouldContainExactly listOf("stop")

          allowExit.countDown()
          oldThread.join(1_000)
          oldThread.isAlive.shouldBeFalse()

          AdminCommandAction()
            .processTrivia(
              "/triviaoff",
              server,
              clientHandler.user,
              clientHandler,
              stopTimeoutMs = 50L,
            )

          server.trivia.shouldBeNull()
          server.triviaThread.shouldBeNull()
          server.switchTrivia.shouldBeFalse()
          events shouldContainExactly
            listOf("stop", "stop", "saveScores(false)", "announce:SupraTrivia has been stopped!")
        } finally {
          allowExit.countDown()
          oldThread.join(1_000)
        }
      }
    }
  })
