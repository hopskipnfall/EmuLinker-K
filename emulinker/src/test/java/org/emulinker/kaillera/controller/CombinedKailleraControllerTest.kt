package org.emulinker.kaillera.controller

import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withTests
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.maps.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.result.shouldBeSuccess
import io.kotest.matchers.shouldBe
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelConfig
import io.netty.channel.ChannelException
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOption
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollDatagramChannel
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.DatagramPacket
import io.netty.channel.socket.nio.NioDatagramChannel
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import org.emulinker.kaillera.access.AccessManager
import org.emulinker.kaillera.access.Silence
import org.emulinker.kaillera.access.TempBan
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage_PING
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage_PONG
import org.emulinker.kaillera.controller.v086.action.ActionModule
import org.emulinker.kaillera.controller.v086.protocol.UserInformation
import org.emulinker.kaillera.controller.v086.protocol.V086Bundle
import org.emulinker.kaillera.model.ConnectionType
import org.emulinker.kaillera.model.KailleraServer
import org.emulinker.kaillera.pico.koinModule
import org.emulinker.testing.TestLoggingBackend
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class CombinedKailleraControllerTest : FunSpec(), KoinComponent {

  private class CountingAccessManager : AccessManager {
    var addressChecks = 0

    override fun isAddressAllowed(address: InetAddress): Boolean {
      addressChecks++
      return true
    }

    override fun isSilenced(address: InetAddress): Boolean = false

    override fun isEmulatorAllowed(emulator: String): Boolean = true

    override fun isGameAllowed(game: String): Boolean = true

    override fun getAccess(address: InetAddress): Int = AccessManager.ACCESS_NORMAL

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

    override fun clearTemp(address: InetAddress, clearAll: Boolean): Boolean = false

    override fun addPermaBan(addressPattern: String, issuer: String?, reason: String?) {}

    override fun addPermaMute(addressPattern: String, issuer: String?, reason: String?) {}

    override fun getTempBan(address: InetAddress): TempBan? = null

    override fun getSilence(address: InetAddress): Silence? = null

    override fun close() {}
  }

  private lateinit var accessManager: CountingAccessManager
  private lateinit var controller: CombinedKailleraController
  private lateinit var server: KailleraServer
  private lateinit var channel: EmbeddedChannel

  init {
    context("handleReceived") {
      beforeEach {
        TestLoggingBackend.logs.loggerToMessage.clear()
        accessManager = CountingAccessManager()
        startKoin {
          allowOverride(true)
          modules(koinModule, ActionModule, module { single<AccessManager> { accessManager } })
        }
        controller = get()
        server = get()
        channel = EmbeddedChannel(controller)
      }

      afterEach {
        try {
          if (::channel.isInitialized) channel.finishAndReleaseAll()
        } finally {
          try {
            if (::controller.isInitialized) controller.stop()
          } finally {
            stopKoin()
            TestLoggingBackend.logs.loggerToMessage.clear()
          }
        }
      }

      context("malformed connect messages are dropped without allocating a session") {
        withTests(
          mapOf(
            "PING" to "PING",
            "HELLO" to "HELLO",
            "HELLO_NUL" to "HELLO\u0000",
            "HELLO_missing_terminator" to "HELLO0.83",
            "TOO" to "TOO",
            "HELLOD00D" to "HELLOD00D",
            "HELLOD00D_NUL" to "HELLOD00D\u0000",
            "PONG" to "PONG",
          )
        ) { malformedPayload ->
          val sender = InetSocketAddress("127.0.0.1", 40001)
          val serverAddress = InetSocketAddress("127.0.0.1", 27888)

          val malformedBuf = Unpooled.copiedBuffer(malformedPayload, Charsets.ISO_8859_1)
          channel.writeInbound(DatagramPacket(malformedBuf, serverAddress, sender))
          channel.runPendingTasks()

          controller.clientHandlers.shouldBeEmpty()
          server.usersMap.shouldBeEmpty()
          accessManager.addressChecks shouldBe 0
          channel.readOutbound<DatagramPacket>().shouldBeNull()

          // A subsequent valid PING from the same address must still receive PONG.
          val pingBuf = Unpooled.buffer(ConnectMessage_PING.bodyBytesPlusMessageIdType)
          ConnectMessage_PING.writeTo(pingBuf)
          channel.writeInbound(DatagramPacket(pingBuf, serverAddress, sender))
          channel.runPendingTasks()

          val pongPacket = channel.readOutbound<DatagramPacket>().shouldNotBeNull()
          try {
            pongPacket.recipient() shouldBe sender
            ConnectMessage.parse(pongPacket.content()) shouldBeSuccess ConnectMessage_PONG
          } finally {
            pongPacket.release()
          }
          controller.clientHandlers.shouldBeEmpty()
          server.usersMap.shouldBeEmpty()
        }
      }

      test("unrecognized first packet falls through to V086 connection handling") {
        val sender = InetSocketAddress("127.0.0.1", 40002)
        val serverAddress = InetSocketAddress("127.0.0.1", 27888)

        val loginBundle =
          V086Bundle.Single(
            UserInformation(
              messageNumber = 0,
              username = "Tester",
              clientType = "Mupen64Plus",
              connectionType = ConnectionType.LAN,
            )
          )
        val loginBuf = Unpooled.buffer(128)
        loginBundle.writeTo(loginBuf)
        channel.writeInbound(DatagramPacket(loginBuf, serverAddress, sender))
        channel.runPendingTasks()

        accessManager.addressChecks shouldBe 1
        controller.clientHandlers shouldContainKey sender
        server.usersMap shouldHaveSize 1

        val response = channel.readOutbound<DatagramPacket>().shouldNotBeNull()
        response.release()
      }
    }

    context("configureReceiveBuffer") {
      beforeEach { TestLoggingBackend.logs.loggerToMessage.clear() }
      afterEach { TestLoggingBackend.logs.loggerToMessage.clear() }

      test(
        "catches ChannelException from setOption, logs single warning, and still queries buffer"
      ) {
        val config = mock<ChannelConfig>()
        val channel = mock<Channel>()
        whenever(channel.config()).thenReturn(config)
        whenever(
            config.setOption(
              ChannelOption.SO_RCVBUF,
              CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES,
            )
          )
          .thenThrow(ChannelException("ENOBUFS"))
        whenever(config.getOption(ChannelOption.SO_RCVBUF)).thenReturn(2 * 1024 * 1024)

        val granted = CombinedKailleraController.configureReceiveBuffer(channel)

        granted shouldBe 2 * 1024 * 1024
        verify(config).getOption(ChannelOption.SO_RCVBUF)
        TestLoggingBackend.logs.shouldHaveLoggedMatching(
          Regex("Could not raise UDP receive buffer to \\d+ bytes; keeping OS default\\.")
        )
        TestLoggingBackend.logs.loggerToMessage.shouldBeEmpty()
      }

      test("handles setOption returning false, logs single warning, and still queries buffer") {
        val config = mock<ChannelConfig>()
        val channel = mock<Channel>()
        whenever(channel.config()).thenReturn(config)
        whenever(
            config.setOption(
              ChannelOption.SO_RCVBUF,
              CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES,
            )
          )
          .thenReturn(false)
        whenever(config.getOption(ChannelOption.SO_RCVBUF)).thenReturn(2 * 1024 * 1024)

        val granted = CombinedKailleraController.configureReceiveBuffer(channel)

        granted shouldBe 2 * 1024 * 1024
        verify(config).getOption(ChannelOption.SO_RCVBUF)
        TestLoggingBackend.logs.shouldHaveLoggedMatching(
          Regex("Could not raise UDP receive buffer to \\d+ bytes; keeping OS default\\.")
        )
        TestLoggingBackend.logs.loggerToMessage.shouldBeEmpty()
      }

      test("logs warning when OS silently clamps granted buffer below requested size") {
        val config = mock<ChannelConfig>()
        val channel = mock<Channel>()
        whenever(channel.config()).thenReturn(config)
        whenever(
            config.setOption(
              ChannelOption.SO_RCVBUF,
              CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES,
            )
          )
          .thenReturn(true)
        whenever(config.getOption(ChannelOption.SO_RCVBUF)).thenReturn(2 * 1024 * 1024)

        val granted = CombinedKailleraController.configureReceiveBuffer(channel)

        granted shouldBe 2 * 1024 * 1024
        TestLoggingBackend.logs.shouldHaveLoggedMatching(
          Regex(
            "The OS only granted a \\d+ byte UDP receive buffer \\(asked for \\d+\\)\\..*net\\.core\\.rmem_max=\\d+.*"
          )
        )
        TestLoggingBackend.logs.loggerToMessage.shouldBeEmpty()
      }

      test("returns null when getOption returns null") {
        val config = mock<ChannelConfig>()
        val channel = mock<Channel>()
        whenever(channel.config()).thenReturn(config)
        whenever(
            config.setOption(
              ChannelOption.SO_RCVBUF,
              CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES,
            )
          )
          .thenReturn(true)
        whenever(config.getOption(ChannelOption.SO_RCVBUF)).thenReturn(null)

        val granted = CombinedKailleraController.configureReceiveBuffer(channel)

        granted.shouldBeNull()
        TestLoggingBackend.logs.loggerToMessage.shouldBeEmpty()
      }

      test("returns granted buffer with no warnings when OS grants requested size") {
        val config = mock<ChannelConfig>()
        val channel = mock<Channel>()
        whenever(channel.config()).thenReturn(config)
        whenever(
            config.setOption(
              ChannelOption.SO_RCVBUF,
              CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES,
            )
          )
          .thenReturn(true)
        whenever(config.getOption(ChannelOption.SO_RCVBUF)).thenReturn(8 * 1024 * 1024)

        val granted = CombinedKailleraController.configureReceiveBuffer(channel)

        granted shouldBe 8 * 1024 * 1024
        TestLoggingBackend.logs.loggerToMessage.shouldBeEmpty()
      }

      test("applies SO_RCVBUF after bind on a real NioDatagramChannel") {
        val group = MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory())
        try {
          val ch =
            Bootstrap()
              .group(group)
              .channel(NioDatagramChannel::class.java)
              .handler(
                object : SimpleChannelInboundHandler<DatagramPacket>() {
                  override fun channelRead0(ctx: ChannelHandlerContext, msg: DatagramPacket) {}
                }
              )
              .bind(InetSocketAddress("127.0.0.1", 0))
              .sync()
              .channel()
          try {
            val initialSize = ch.config().getOption(ChannelOption.SO_RCVBUF)
            val granted = CombinedKailleraController.configureReceiveBuffer(ch)
            granted.shouldNotBeNull()
            granted shouldBeGreaterThan 0
            granted shouldBeGreaterThanOrEqual
              minOf(initialSize, CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES)
          } finally {
            ch.close().sync()
          }
        } finally {
          group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync()
        }
      }

      test("applies SO_RCVBUF after bind on a real EpollDatagramChannel when available") {
        if (!Epoll.isAvailable()) return@test
        val group = MultiThreadIoEventLoopGroup(1, EpollIoHandler.newFactory())
        try {
          val ch =
            Bootstrap()
              .group(group)
              .channel(EpollDatagramChannel::class.java)
              .handler(
                object : SimpleChannelInboundHandler<DatagramPacket>() {
                  override fun channelRead0(ctx: ChannelHandlerContext, msg: DatagramPacket) {}
                }
              )
              .bind(InetSocketAddress("127.0.0.1", 0))
              .sync()
              .channel()
          try {
            val initialSize = ch.config().getOption(ChannelOption.SO_RCVBUF)
            val granted = CombinedKailleraController.configureReceiveBuffer(ch)
            granted.shouldNotBeNull()
            granted shouldBeGreaterThan 0
            granted shouldBeGreaterThanOrEqual
              minOf(initialSize, CombinedKailleraController.REQUESTED_RECEIVE_BUFFER_BYTES)
          } finally {
            ch.close().sync()
          }
        } finally {
          group.shutdownGracefully(0, 5, TimeUnit.SECONDS).sync()
        }
      }
    }
  }
}
