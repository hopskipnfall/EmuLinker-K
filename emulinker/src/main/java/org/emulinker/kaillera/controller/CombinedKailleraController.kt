package org.emulinker.kaillera.controller

import com.codahale.metrics.MetricRegistry
import com.google.common.flogger.FluentLogger
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufAllocator
import io.netty.buffer.PooledByteBufAllocator
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOption
import io.netty.channel.IoHandlerFactory
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.channel.epoll.Epoll
import io.netty.channel.epoll.EpollDatagramChannel
import io.netty.channel.epoll.EpollIoHandler
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.DatagramPacket
import io.netty.channel.socket.nio.NioDatagramChannel
import io.netty.util.concurrent.FastThreadLocal
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.emulinker.config.RuntimeFlags
import org.emulinker.kaillera.access.AccessManager
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage_PING
import org.emulinker.kaillera.controller.connectcontroller.protocol.ConnectMessage_PONG
import org.emulinker.kaillera.controller.connectcontroller.protocol.MalformedConnectMessageException
import org.emulinker.kaillera.controller.connectcontroller.protocol.RequestPrivateKailleraPortRequest
import org.emulinker.kaillera.controller.connectcontroller.protocol.RequestPrivateKailleraPortResponse
import org.emulinker.kaillera.controller.v086.V086ClientHandler
import org.emulinker.kaillera.model.KailleraServer
import org.emulinker.kaillera.model.exception.NewConnectionException
import org.emulinker.kaillera.model.exception.ServerFullException
import org.emulinker.util.EmuLang.getStringOrNull
import org.emulinker.util.EmuUtil.formatSocketAddress

class CombinedKailleraController(
  private val flags: RuntimeFlags,
  private val accessManager: AccessManager,
  kailleraServerController: KailleraServerController,
  private val server: KailleraServer,
  /** Shared with the [V086ClientHandler]s this controller creates. */
  val metrics: MetricRegistry,
) : SimpleChannelInboundHandler<DatagramPacket>() {
  private var boundPort: Int? = null

  private var stopFlag = false

  private lateinit var nettyChannel: Channel

  fun alloc(): ByteBufAllocator = SecurityContext.handlerContext?.alloc() ?: nettyChannel.alloc()

  /**
   * Sends [datagramPacket] to its recipient.
   *
   * While a received datagram is being handled the packet is only queued: it is flushed in
   * [channelReadComplete], after the whole batch of datagrams that arrived together, so the native
   * transport can send them with a single `sendmmsg` system call. (Reads are still one `recvmsg`
   * per datagram: Netty only batches those when `MAX_DATAGRAM_PAYLOAD_SIZE` is set.)
   */
  fun send(datagramPacket: DatagramPacket) {
    val ctx = SecurityContext.handlerContext
    if (ctx != null) {
      ctx.write(datagramPacket)
    } else {
      nettyChannel.writeAndFlush(datagramPacket)
    }
  }

  @Synchronized
  fun stop() {
    if (stopFlag) return
    for (controller in controllersMap.values) {
      controller.stop()
    }
    server.stop()
    stopFlag = true
  }

  @Synchronized
  fun bind(
    port: Int
  ): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> =
    embeddedServer(Netty, port = port) {
        val useEpoll = Epoll.isAvailable()
        val ioHandlerFactory: IoHandlerFactory =
          if (useEpoll) EpollIoHandler.newFactory() else NioIoHandler.newFactory()
        if (useEpoll) {
          logger.atInfo().log("Network transport: native epoll")
        } else {
          // Expected on macOS and Windows. On Linux it means the native library could not be
          // loaded (for example a noexec temp directory or an unsupported libc), and the portable
          // transport is noticeably less efficient, so include the reason there.
          val onLinux = System.getProperty("os.name").orEmpty().contains("linux", ignoreCase = true)
          logger
            .atInfo()
            .withCause(if (onLinux) Epoll.unavailabilityCause() else null)
            .log("Network transport: NIO (native epoll is unavailable)")
        }
        val group = MultiThreadIoEventLoopGroup(ioHandlerFactory)

        try {
          Bootstrap().apply {
            group(group)
            channel(
              if (useEpoll) EpollDatagramChannel::class.java else NioDatagramChannel::class.java
            )
            option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT)
            option(ChannelOption.SO_BROADCAST, true)
            handler(
              object : io.netty.channel.ChannelInitializer<Channel>() {
                override fun initChannel(ch: Channel) {
                  ch.pipeline().addLast(this@CombinedKailleraController)
                  ch.pipeline().addLast(GlobalExceptionHandler())
                }
              }
            )

            val boundChannel = bind(port).sync().channel()
            nettyChannel = boundChannel
            boundPort = port
            // Run server maintenance on the thread that handles packets.
            server.stateExecutor = boundChannel.eventLoop()
            configureReceiveBuffer(boundChannel)
            registerShutdownHook(boundChannel)

            // Warmup the event loop.
            boundChannel.eventLoop().submit {
              try {
                val buffer = alloc().buffer(bufferSize)
                ConnectMessage_PING.writeTo(buffer)
                ConnectMessage.parse(buffer)
                buffer.release()
                logger.atFine().log("Server warmup complete.")
              } catch (e: Exception) {
                logger.atWarning().withCause(e).log("Server warmup failed.")
              }
            }

            boundChannel.closeFuture().sync()
          }
        } finally {
          group.shutdownGracefully()
        }
      }
      .start(true)

  private fun registerShutdownHook(channel: Channel) {
    Runtime.getRuntime()
      .addShutdownHook(
        thread(start = false) {
          logger.atInfo().log("Received SIGTERM, shutting down gracefully.")
          try {
            server.announce(
              getStringOrNull("KailleraServerImpl.ServerShuttingDown")
                ?: "The server is shutting down",
              gamesAlso = true,
            )
            Thread.sleep(1_000)

            for (handler in clientHandlers.values) {
              try {
                server.quit(
                  handler.user,
                  getStringOrNull("KailleraServerImpl.ServerShuttingDown")
                    ?: "The server is shutting down",
                )
              } catch (e: Exception) {
                // One user failing to quit (for example one who already left) must not stop
                // everyone else from being notified.
                logger.atWarning().withCause(e).log("Failed to quit %s during shutdown", handler)
              }
            }
            // Give the server time to notify everyone they are being kicked.
            Thread.sleep(1_000)
          } finally {
            channel.close()
          }
        }
      )
  }

  /** Map of protocol name (e.g. "0.86") to [KailleraServerController]. */
  // TODO(nue): Since there is only one, we could just remove this for now..
  private var controllersMap =
    ConcurrentHashMap<String, KailleraServerController>().also {
      it.putAll(kailleraServerController.clientTypes.associateWith { kailleraServerController })
    }

  val clientHandlers = ConcurrentHashMap<InetSocketAddress, V086ClientHandler>()

  val bufferSize: Int = flags.v086BufferSize

  private fun handleReceived(buffer: ByteBuf, remoteSocketAddress: InetSocketAddress) {
    // Note: The the port also has to match. Users relaunching their kaillera clients and connecting
    // again will most likely be connecting from a different port.
    var handler = clientHandlers[remoteSocketAddress]
    if (handler == null) {
      // User is new. It's either a ConnectMessage or it's the user's first message after
      // reconnecting to the server via the dictated port.
      val connectMessageResult: Result<ConnectMessage> = ConnectMessage.parse(buffer)
      if (connectMessageResult.isSuccess) {
        when (val connectMessage = connectMessageResult.getOrThrow()) {
          is ConnectMessage_PING -> {
            val buf = alloc().buffer(bufferSize)
            ConnectMessage_PONG.writeTo(buf)
            send(DatagramPacket(buf, remoteSocketAddress))
          }

          is RequestPrivateKailleraPortRequest -> {
            when (val p = connectMessage.protocol) {
              "0.83" -> {
                val buf = alloc().buffer(bufferSize)
                RequestPrivateKailleraPortResponse(flags.serverPort).writeTo(buf)
                send(DatagramPacket(buf, remoteSocketAddress))
              }
              else -> {
                logger.atWarning().log("Attempted login with unsupported protocol: %s", p)
              }
            }
          }

          else -> {
            logger
              .atWarning()
              .log(
                "Received unexpected message type from %s: %s",
                formatSocketAddress(remoteSocketAddress),
                connectMessageResult,
              )
          }
        }
        // We successfully parsed a connection message and handled it so return.
        return
      }
      val parseError = connectMessageResult.exceptionOrNull()
      if (parseError is MalformedConnectMessageException) {
        logger
          .atWarning()
          .atMostEvery(5, TimeUnit.SECONDS)
          .withCause(parseError)
          .log(
            "Dropping malformed connect message from %s",
            formatSocketAddress(remoteSocketAddress),
          )
        return
      }

      // TODO(nue): I'm almost certain this can be removed?
      // The message should be parsed as a V086Message. Reset it.
      buffer.resetReaderIndex()

      if (!accessManager.isAddressAllowed(remoteSocketAddress.address)) {
        logger
          .atWarning()
          .log("AccessManager denied connection from %s", formatSocketAddress(remoteSocketAddress))
        return
      }

      handler =
        try {
          val protocolController: KailleraServerController = controllersMap.elements().nextElement()
          // TODO(nue): Don't hardcode this.
          protocolController.newConnection(
            remoteSocketAddress,
            "v086",
            this@CombinedKailleraController,
          )
        } catch (e: ServerFullException) {
          logger
            .atFine()
            .withCause(e)
            .log("Sending server full response to %s", formatSocketAddress(remoteSocketAddress))
          return
        } catch (e: NewConnectionException) {
          logger.atSevere().withCause(e).log("Couldn't create connection")
          return
        }

      clientHandlers[remoteSocketAddress] = handler
    }
    handler.handleReceived(buffer, remoteSocketAddress)
  }

  override fun channelRead0(ctx: ChannelHandlerContext, packet: DatagramPacket) {
    try {
      SecurityContext.handlerContext = ctx
      handleReceived(packet.content(), packet.sender())
    } finally {
      SecurityContext.remove()
    }
  }

  override fun channelReadComplete(ctx: ChannelHandlerContext) {
    // Send everything queued by [send] while handling this batch of datagrams.
    ctx.flush()
    super.channelReadComplete(ctx)
  }

  override fun channelRegistered(ctx: ChannelHandlerContext) {
    // This is only used by tests right now.
    if (!this::nettyChannel.isInitialized) this.nettyChannel = ctx.channel()

    logger.atInfo().log("Ready to accept connections on port %d", flags.serverPort)
    super.channelRegistered(ctx)
  }

  internal companion object {
    private val logger = FluentLogger.forEnclosingClass()

    const val REQUESTED_RECEIVE_BUFFER_BYTES = 4 * 1024 * 1024

    /**
     * Best-effort request for a larger OS UDP receive buffer on an already-bound [channel].
     *
     * All clients send at roughly the same moment every frame, and the thread that reads them can
     * be paused (garbage collection, a busy core) for several milliseconds. Whatever does not fit
     * in the socket buffer is dropped by the kernel and costs the client a retransmit timeout (a
     * visible stall). The default of ~200 KB holds only a few hundred small datagrams, so ask for
     * more.
     *
     * Applied after binding rather than via `Bootstrap.option`: Linux silently caps `SO_RCVBUF` at
     * twice `net.core.rmem_max`, whereas BSD kernels (macOS, FreeBSD, OpenBSD) reject requests
     * above `kern.ipc.maxsockbuf` with `ENOBUFS`. Under Netty 4.2 a failing `Bootstrap` option
     * closes the channel and aborts startup instead of keeping the OS default.
     */
    fun configureReceiveBuffer(
      channel: Channel,
      requestedBytes: Int = REQUESTED_RECEIVE_BUFFER_BYTES,
    ): Int? {
      var setSucceeded = true
      try {
        if (!channel.config().setOption(ChannelOption.SO_RCVBUF, requestedBytes)) {
          setSucceeded = false
          logger
            .atWarning()
            .log(
              "Could not raise UDP receive buffer to %d bytes; keeping OS default.",
              requestedBytes,
            )
        }
      } catch (e: Exception) {
        setSucceeded = false
        logger
          .atWarning()
          .withCause(e)
          .log(
            "Could not raise UDP receive buffer to %d bytes; keeping OS default.",
            requestedBytes,
          )
      }

      val grantedReceiveBuffer: Int? =
        try {
          channel.config().getOption(ChannelOption.SO_RCVBUF)
        } catch (e: Exception) {
          logger.atWarning().withCause(e).log("Could not query UDP receive buffer size.")
          return null
        }

      if (grantedReceiveBuffer == null) {
        return null
      }

      logger.atInfo().log("UDP receive buffer: %d bytes", grantedReceiveBuffer)
      if (setSucceeded && grantedReceiveBuffer < requestedBytes) {
        logger
          .atWarning()
          .log(
            "The OS only granted a %d byte UDP receive buffer (asked for %d). Packets can be " +
              "dropped when many players send at once. On Linux, raise it with e.g. " +
              "`sudo sysctl -w net.core.rmem_max=%d` and restart.",
            grantedReceiveBuffer,
            requestedBytes,
            requestedBytes,
          )
      }
      return grantedReceiveBuffer
    }
  }

  private object SecurityContext {
    private val CTX_HOLDER = FastThreadLocal<ChannelHandlerContext>()

    var handlerContext: ChannelHandlerContext?
      set(value) {
        CTX_HOLDER.set(value)
      }
      get() = CTX_HOLDER.get()

    fun remove() = CTX_HOLDER.remove()
  }
}
