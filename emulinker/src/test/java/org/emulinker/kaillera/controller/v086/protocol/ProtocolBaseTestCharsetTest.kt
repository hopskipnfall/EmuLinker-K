package org.emulinker.kaillera.controller.v086.protocol

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.Charset
import org.emulinker.kaillera.model.ConnectionType
import org.emulinker.util.ProtocolCharset

class ProtocolBaseTestCharsetTest :
  FunSpec({
    val shiftJis = Charset.forName("Shift_JIS")

    afterEach { ProtocolCharset.overrideForTesting(shiftJis) }

    test("resets ProtocolCharset to Shift_JIS before subclass property initializers run") {
      ProtocolCharset.overrideForTesting(Charsets.UTF_8)

      val spec =
        object : ProtocolBaseTest() {
          val charsetAtInit: Charset = ProtocolCharset.value
          val message =
            UserInformation(
              MESSAGE_NUMBER,
              username = "鵺",
              clientType = "My Emulator",
              connectionType = ConnectionType.LAN,
            )
        }

      spec.charsetAtInit shouldBe shiftJis
      // "鵺" encodes to 2 bytes in Shift_JIS vs 3 bytes in UTF-8: (2 + 1) + (11 + 1) + 1 = 16.
      spec.message.bodyBytes shouldBe 16
    }

    test("resets ProtocolCharset to Shift_JIS before subclass body lambda runs") {
      ProtocolCharset.overrideForTesting(Charsets.UTF_8)

      var charsetInBody: Charset? = null
      object : ProtocolBaseTest({ charsetInBody = ProtocolCharset.value }) {}

      charsetInBody shouldBe shiftJis
    }
  })
