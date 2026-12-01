package org.emulinker.kaillera.controller.connectcontroller.protocol

import io.kotest.datatest.withTests
import io.kotest.matchers.result.shouldBeFailure
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import io.netty.buffer.Unpooled
import org.emulinker.kaillera.controller.messaging.MessageFormatException
import org.emulinker.kaillera.controller.v086.V086Utils
import org.emulinker.kaillera.controller.v086.protocol.ProtocolBaseTest

class ConnectMessageTest :
  ProtocolBaseTest({
    test("unrecognized bytes fail with plain MessageFormatException and reset readerIndex") {
      val byteBuf = Unpooled.buffer(4096)
      byteBuf.writeBytes(V086Utils.hexStringToByteBuffer(UNKNOWN_BYTES))
      byteBuf.readableBytes() shouldBe 2

      val result = ConnectMessage.parse(byteBuf)

      val error = result.shouldBeFailure()
      error.shouldBeInstanceOf<MessageFormatException>()
      error.shouldNotBeInstanceOf<MalformedConnectMessageException>()
      byteBuf.readableBytes() shouldBe 2
    }

    test("V086-style leading bytes fail with plain MessageFormatException and reset readerIndex") {
      val byteBuf = Unpooled.wrappedBuffer(byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x05, 0x00))

      val result = ConnectMessage.parse(byteBuf)

      val error = result.shouldBeFailure()
      error.shouldBeInstanceOf<MessageFormatException>()
      error.shouldNotBeInstanceOf<MalformedConnectMessageException>()
      byteBuf.readableBytes() shouldBe 6
    }

    context("malformed messages with known prefixes fail with MalformedConnectMessageException") {
      // Datagrams from unknown senders are parsed here first, so these must never throw and must
      // be distinguishable from unrecognized V086 packets.
      withTests(
        mapOf(
          "HELLO" to "HELLO",
          "HELLO_NUL" to "HELLO\u0000",
          "HELLO_missing_terminator" to "HELLO0.83",
          "HELLOD00D" to "HELLOD00D",
          "HELLOD00D_NUL" to "HELLOD00D\u0000",
          "HELLOD00D_non_numeric_port" to "HELLOD00Dabc\u0000",
          "PING" to "PING",
          "PING_bad_terminator" to "PING!",
          "PONG" to "PONG",
          "TOO" to "TOO",
        )
      ) { text ->
        val byteBuf = Unpooled.buffer(64)
        byteBuf.writeBytes(text.toByteArray(Charsets.ISO_8859_1))

        val result = ConnectMessage.parse(byteBuf)

        result.shouldBeFailure<MalformedConnectMessageException>()
        byteBuf.readableBytes() shouldBe text.length
      }
    }
  }) {

  private companion object {
    const val UNKNOWN_BYTES = "42, 42"
  }
}
