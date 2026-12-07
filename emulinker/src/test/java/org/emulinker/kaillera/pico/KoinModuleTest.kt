package org.emulinker.kaillera.pico

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withTests
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.StringReader
import java.nio.charset.Charset
import org.apache.commons.configuration.Configuration
import org.emulinker.config.RuntimeFlags
import org.emulinker.kaillera.controller.CombinedKailleraController
import org.emulinker.kaillera.controller.v086.action.ActionModule
import org.emulinker.kaillera.model.KailleraServer
import org.emulinker.util.EmuLang
import org.emulinker.util.EmuLinkerPropertiesConfig
import org.emulinker.util.ProtocolCharset
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.koinApplication
import org.koin.dsl.module

private fun resolveFlags(cfg: String): RuntimeFlags {
  val app = koinApplication {
    allowOverride(true)
    modules(
      koinModule,
      module {
        single<Configuration> {
          object : EmuLinkerPropertiesConfig() {
            override fun loadConfiguration() {
              load(StringReader("game.bufferSize=1024\n$cfg\n"))
            }
          }
        }
      },
    )
  }
  return try {
    app.koin.get()
  } finally {
    app.close()
  }
}

/** Guards against wiring mistakes: every production dependency must be resolvable from Koin. */
class KoinModuleTest :
  FunSpec({
    val windows1252 = Charset.forName("Windows-1252")
    var previousCharset: Charset? = null

    beforeEach { previousCharset = runCatching { ProtocolCharset.value }.getOrNull() }

    afterEach {
      stopKoin()
      ProtocolCharset.overrideForTesting(previousCharset ?: windows1252)
      EmuLang.updateLanguage("en")
    }

    test("productionGraphResolves") {
      val koin = startKoin { modules(koinModule, ActionModule) }.koin

      koin.get<KailleraServer>().shouldNotBeNull()
      koin.get<CombinedKailleraController>().shouldNotBeNull()
    }

    context("touchKaillera and touchEmulinker boolean flag parsing") {
      withTests(
        nameFn = { "parses '$it' as true" },
        listOf("true", "TRUE", "true,", "yes", "on"),
      ) { value ->
        val flags =
          resolveFlags("masterList.touchKaillera=$value\nmasterList.touchEmulinker=$value\n")
        assertSoftly(flags) {
          touchKaillera.shouldBeTrue()
          touchEmulinker.shouldBeTrue()
        }
      }

      withTests(
        nameFn = { "parses '$it' as false" },
        listOf("false", "false,", "no", "off", "", ",", "notABool"),
      ) { value ->
        val flags =
          resolveFlags("masterList.touchKaillera=$value\nmasterList.touchEmulinker=$value\n")
        assertSoftly(flags) {
          touchKaillera.shouldBeFalse()
          touchEmulinker.shouldBeFalse()
        }
      }

      test("defaults to false when keys are missing") {
        val flags = resolveFlags("")
        assertSoftly(flags) {
          touchKaillera.shouldBeFalse()
          touchEmulinker.shouldBeFalse()
        }
      }
    }

    test("charset strips trailing commas and falls back to Windows-1252 on blank or invalid") {
      assertSoftly {
        resolveFlags("emulinker.charset=Shift_JIS,").charset shouldBe Charset.forName("Shift_JIS")
        resolveFlags("emulinker.charset=Windows-1252,").charset shouldBe windows1252
        resolveFlags("emulinker.charset=").charset shouldBe windows1252
        resolveFlags("emulinker.charset=,").charset shouldBe windows1252
        // UnsupportedCharsetException
        resolveFlags("emulinker.charset=NotARealCharset").charset shouldBe windows1252
        // IllegalCharsetNameException
        resolveFlags("emulinker.charset=bad charset!").charset shouldBe windows1252
      }
    }
  })
