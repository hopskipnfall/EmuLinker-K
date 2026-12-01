package org.emulinker.kaillera.pico

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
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
import org.emulinker.util.EmuLinkerPropertiesConfig
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

private fun resolveFlags(cfg: String): RuntimeFlags {
  val koin = startKoin {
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
    .koin
  return koin.get()
}

/** Guards against wiring mistakes: every production dependency must be resolvable from Koin. */
class KoinModuleTest :
  FunSpec({
    afterEach { stopKoin() }

    test("productionGraphResolves") {
      val koin = startKoin { modules(koinModule, ActionModule) }.koin

      koin.get<KailleraServer>().shouldNotBeNull()
      koin.get<CombinedKailleraController>().shouldNotBeNull()
    }

    test("touchKaillera and touchEmulinker accept trailing commas and default blank to false") {
      val withTrailingCommas =
        resolveFlags("masterList.touchKaillera=true,\nmasterList.touchEmulinker=true,\n")
      assertSoftly(withTrailingCommas) {
        touchKaillera.shouldBeTrue()
        touchEmulinker.shouldBeTrue()
      }
      stopKoin()

      val blank = resolveFlags("masterList.touchKaillera=\nmasterList.touchEmulinker=\n")
      assertSoftly(blank) {
        touchKaillera.shouldBeFalse()
        touchEmulinker.shouldBeFalse()
      }
      stopKoin()

      val explicitFalse =
        resolveFlags("masterList.touchKaillera=false\nmasterList.touchEmulinker=false,\n")
      assertSoftly(explicitFalse) {
        touchKaillera.shouldBeFalse()
        touchEmulinker.shouldBeFalse()
      }
    }

    test("charset strips trailing commas and falls back to Windows-1252 on blank or invalid") {
      val windows1252 = Charset.forName("Windows-1252")

      resolveFlags("emulinker.charset=Shift_JIS,").charset shouldBe Charset.forName("Shift_JIS")
      stopKoin()

      resolveFlags("emulinker.charset=Windows-1252,").charset shouldBe windows1252
      stopKoin()

      resolveFlags("emulinker.charset=").charset shouldBe windows1252
      stopKoin()

      resolveFlags("emulinker.charset=,").charset shouldBe windows1252
      stopKoin()

      // UnsupportedCharsetException
      resolveFlags("emulinker.charset=NotARealCharset").charset shouldBe windows1252
      stopKoin()

      // IllegalCharsetNameException
      resolveFlags("emulinker.charset=bad charset!").charset shouldBe windows1252
    }
  })
