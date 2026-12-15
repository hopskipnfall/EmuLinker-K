package org.emulinker.kaillera.controller

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.socket.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.Charset
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import org.emulinker.kaillera.access.AccessManager
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage
import org.emulinker.kaillera.controller.connectcontroller.protocol.RequestPrivateKailleraPortRequest
import org.emulinker.kaillera.controller.connectcontroller.protocol.RequestPrivateKailleraPortResponse
import org.emulinker.kaillera.controller.v086.action.ActionModule
import org.emulinker.kaillera.controller.v086.protocol.ChatNotification
import org.emulinker.kaillera.controller.v086.protocol.ChatRequest
import org.emulinker.kaillera.controller.v086.protocol.ClientAck
import org.emulinker.kaillera.controller.v086.protocol.ServerAck
import org.emulinker.kaillera.controller.v086.protocol.UserInformation
import org.emulinker.kaillera.controller.v086.protocol.UserJoined
import org.emulinker.kaillera.controller.v086.protocol.V086Bundle
import org.emulinker.kaillera.controller.v086.protocol.V086Message
import org.emulinker.kaillera.model.ConnectionType
import org.emulinker.kaillera.pico.koinModule
import org.emulinker.util.ProtocolCharset
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

class Utf8ClientE2ETest : FunSpec(), KoinComponent {
  private val win1252 = Charset.forName("Windows-1252")
  private val recipient = InetSocketAddress("127.0.0.1", 27888)

  private lateinit var channel: EmbeddedChannel
  private lateinit var controller: CombinedKailleraController

  private val clientCharsets = ConcurrentHashMap<Int, Charset>()
  private val clientQueues = ConcurrentHashMap<Int, ArrayBlockingQueue<Any>>()

  private class AllowAllAccessManager : AccessManager {
    override fun isAddressAllowed(address: InetAddress) = true

    override fun isSilenced(address: InetAddress) = false

    override fun isEmulatorAllowed(emulator: String) = true

    override fun isGameAllowed(game: String) = true

    override fun getAccess(address: InetAddress) = AccessManager.ACCESS_ADMIN

    override fun getAnnouncement(address: InetAddress): String? = null

    override fun addTempBan(
      addressPattern: String,
      duration: Duration,
      issuer: String?,
      reason: String?,
    ) {}

    override fun addTempAdmin(addressPattern: String, duration: Duration) {}

    override fun addTempModerator(addressPattern: String, duration: Duration) {}

    override fun addTempElevated(addressPattern: String, duration: Duration) {}

    override fun addSilenced(
      addressPattern: String,
      duration: Duration,
      issuer: String?,
      reason: String?,
    ) {}

    override fun clearTemp(address: InetAddress, clearAll: Boolean) = false

    override fun addPermaBan(addressPattern: String, issuer: String?, reason: String?) {}

    override fun addPermaMute(addressPattern: String, issuer: String?, reason: String?) {}

    override fun getTempBan(address: InetAddress) = null

    override fun getSilence(address: InetAddress) = null

    override fun close() {}
  }

  private fun pump() {
    while (true) {
      val pkt = channel.readOutbound<DatagramPacket>() ?: break
      try {
        val port = pkt.recipient().port
        val content = pkt.content()
        val connect = ConnectMessage.parse(content)
        if (connect.isSuccess && connect.getOrNull() is RequestPrivateKailleraPortResponse) {
          clientQueues[port]?.add(connect.getOrThrow())
          continue
        }
        content.resetReaderIndex()
        val clientCs = clientCharsets[port] ?: win1252
        val bundle = ProtocolCharset.withCharset(clientCs) { V086Bundle.parse(content, -1) }
        val msgs =
          when (bundle) {
            is V086Bundle.Single -> listOf(bundle.message)
            is V086Bundle.Multi -> bundle.messages.filterNotNull().sortedBy { it.messageNumber }
          }
        for (m in msgs) {
          clientQueues[port]?.add(m)
        }
      } finally {
        pkt.release()
      }
    }
  }

  private inner class TestClient(
    private val port: Int,
    val username: String,
    val clientType: String,
    val wireCharset: Charset,
  ) {
    private val sender = InetSocketAddress("127.0.0.1", port)
    private var msgNum = -1
    private val seen = mutableSetOf<Int>()
    private val queue = ArrayBlockingQueue<Any>(200)

    init {
      clientCharsets[port] = wireCharset
      clientQueues[port] = queue
    }

    private fun sendBundle(msg: V086Message) {
      val buf =
        ProtocolCharset.withCharset(wireCharset) {
          val bundle = V086Bundle.Single(msg)
          Unpooled.buffer(256).apply { bundle.writeTo(this) }
        }
      channel.writeInbound(DatagramPacket(buf, recipient, sender))
    }

    fun nextMatching(predicate: (V086Message) -> Boolean): V086Message {
      repeat(200) {
        pump()
        while (true) {
          val item = queue.poll() ?: break
          if (item is V086Message && seen.add(item.messageNumber)) {
            if (predicate(item)) return item
          }
        }
        Thread.sleep(5)
      }
      error("Timed out waiting for matching message for $username")
    }

    fun login() {
      val hello = RequestPrivateKailleraPortRequest("0.83")
      val hbuf = Unpooled.buffer(hello.bodyBytesPlusMessageIdType).apply { hello.writeTo(this) }
      channel.writeInbound(DatagramPacket(hbuf, recipient, sender))
      pump()
      queue.clear()

      sendBundle(UserInformation(++msgNum, username, clientType, ConnectionType.LAN))
      repeat(100) {
        pump()
        while (true) {
          val item = queue.poll() ?: break
          if (item is V086Message && seen.add(item.messageNumber)) {
            when (item) {
              is ServerAck -> sendBundle(ClientAck(++msgNum))
              is UserJoined -> if (item.username == username) return
              else -> {}
            }
          }
        }
        Thread.sleep(5)
      }
      error("Timed out logging in $username")
    }

    fun sendChat(text: String) {
      sendBundle(ChatRequest(++msgNum, text))
    }
  }

  init {
    beforeEach {
      ProtocolCharset.overrideForTesting(win1252)
      clientCharsets.clear()
      clientQueues.clear()
      startKoin {
        allowOverride(true)
        modules(
          koinModule,
          ActionModule,
          module { single<AccessManager> { AllowAllAccessManager() } },
        )
      }
      controller = get()
      channel = EmbeddedChannel(controller)
    }

    afterEach {
      channel.close()
      stopKoin()
    }

    test("UTF-8 RMG-K client and Windows-1252 legacy client exchange Spanish chat cleanly") {
      val rmgk = TestClient(28001, "Señor", "RMG-K v0.9.16", Charsets.UTF_8)
      val legacy = TestClient(28002, "Kamilo", "MAMEUI++ 0.132u1 (Jun 20 2009)", win1252)

      rmgk.login()
      legacy.login()

      // RMG-K sends UTF-8 Spanish text; both clients decode it cleanly in their own wire charset.
      rmgk.sendChat("mañana está bien ¿sí?")
      val rmgkSeesOwn =
        rmgk.nextMatching { it is ChatNotification && it.username == "Señor" } as ChatNotification
      val legacySeesRmgk =
        legacy.nextMatching { it is ChatNotification && it.username == "Señor" } as ChatNotification
      rmgkSeesOwn.message shouldBe "mañana está bien ¿sí?"
      legacySeesRmgk.message shouldBe "mañana está bien ¿sí?"

      // Legacy client sends Windows-1252 Spanish text; both clients decode it cleanly in their own
      // wire charset.
      legacy.sendChat("confía en mí")
      val rmgkSeesLegacy =
        rmgk.nextMatching { it is ChatNotification && it.username == "Kamilo" } as ChatNotification
      val legacySeesOwn =
        legacy.nextMatching { it is ChatNotification && it.username == "Kamilo" }
          as ChatNotification
      rmgkSeesLegacy.message shouldBe "confía en mí"
      legacySeesOwn.message shouldBe "confía en mí"
    }
  }
}
