package org.emulinker.util

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.netty.buffer.Unpooled
import java.nio.charset.Charset
import kotlin.time.Duration.Companion.milliseconds
import org.emulinker.kaillera.controller.v086.protocol.InformationMessage
import org.emulinker.kaillera.controller.v086.protocol.UserInformation
import org.emulinker.kaillera.controller.v086.protocol.UserJoined
import org.emulinker.kaillera.model.ConnectionType

class ProtocolCharsetTest :
  FunSpec({
    val win1252 = Charset.forName("Windows-1252")

    beforeEach { ProtocolCharset.overrideForTesting(win1252) }

    test("forClient returns UTF-8 for RMG-K variants and server default for legacy clients") {
      ProtocolCharset.forClient("RMG-K v0.9.16") shouldBe Charsets.UTF_8
      ProtocolCharset.forClient("rmg-k vdev-1234") shouldBe Charsets.UTF_8
      ProtocolCharset.forClient("MAMEUI++ 0.132u1 (Jun 20 2009)") shouldBe win1252
      ProtocolCharset.forClient("Project 64k 0.13 (01 Aug 2003)") shouldBe win1252
      ProtocolCharset.withCharset(Charsets.UTF_8) {
        ProtocolCharset.forClient("MAMEUI++ 0.132u1 (Jun 20 2009)") shouldBe win1252
      }
    }

    test("withCharset scopes ProtocolCharset.value and restores on exit or exception") {
      ProtocolCharset.value shouldBe win1252
      ProtocolCharset.defaultValue shouldBe win1252

      ProtocolCharset.withCharset(Charsets.UTF_8) {
        ProtocolCharset.value shouldBe Charsets.UTF_8
        ProtocolCharset.defaultValue shouldBe win1252

        ProtocolCharset.withCharset(Charsets.ISO_8859_1) {
          ProtocolCharset.value shouldBe Charsets.ISO_8859_1
        }
        ProtocolCharset.value shouldBe Charsets.UTF_8
      }
      ProtocolCharset.value shouldBe win1252

      shouldThrow<IllegalStateException> {
        ProtocolCharset.withCharset(Charsets.UTF_8) {
          ProtocolCharset.value shouldBe Charsets.UTF_8
          throw IllegalStateException("boom")
        }
      }
      ProtocolCharset.value shouldBe win1252
    }

    test("V086 messages recompute bodyBytes for the active charset") {
      val info = InformationMessage(0, "server", "Estás")
      // Windows-1252: "server\0" (7) + "Estás\0" (6) = 13
      info.bodyBytes shouldBe 13
      // UTF-8: "server\0" (7) + "Estás\0" (7, since á is 2 bytes) = 14
      ProtocolCharset.withCharset(Charsets.UTF_8) { info.bodyBytes shouldBe 14 }

      val joined = UserJoined(0, "Señor", 1, 10.milliseconds, ConnectionType.LAN)
      val win1252Len = joined.bodyBytes
      ProtocolCharset.withCharset(Charsets.UTF_8) { joined.bodyBytes shouldBe win1252Len + 1 }
    }

    test("UserInformation decodes UTF-8 username for RMG-K on a Windows-1252 server") {
      val buf = Unpooled.buffer()
      try {
        buf.writeBytes("Señor".toByteArray(Charsets.UTF_8))
        buf.writeByte(0)
        buf.writeBytes("RMG-K v0.9.16".toByteArray(Charsets.UTF_8))
        buf.writeByte(0)
        buf.writeByte(ConnectionType.LAN.byteValue.toInt())

        val parsed = UserInformation.UserInformationSerializer.read(buf, 0).getOrThrow()
        parsed.username shouldBe "Señor"
        parsed.clientType shouldBe "RMG-K v0.9.16"
      } finally {
        buf.release()
      }
    }

    test("UserInformation decodes Windows-1252 username for legacy clients") {
      val buf = Unpooled.buffer()
      try {
        buf.writeBytes("Señor".toByteArray(win1252))
        buf.writeByte(0)
        buf.writeBytes("MAMEUI++ 0.132u1".toByteArray(win1252))
        buf.writeByte(0)
        buf.writeByte(ConnectionType.LAN.byteValue.toInt())

        val parsed = UserInformation.UserInformationSerializer.read(buf, 0).getOrThrow()
        parsed.username shouldBe "Señor"
        parsed.clientType shouldBe "MAMEUI++ 0.132u1"
      } finally {
        buf.release()
      }
    }

    test("UserInformation fails cleanly when username has no null terminator") {
      val buf = Unpooled.wrappedBuffer("NoNullTerminator".toByteArray(Charsets.UTF_8))
      try {
        UserInformation.UserInformationSerializer.read(buf, 0).isFailure shouldBe true
      } finally {
        buf.release()
      }
    }
  })
