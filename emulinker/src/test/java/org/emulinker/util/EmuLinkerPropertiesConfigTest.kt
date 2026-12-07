package org.emulinker.util

import io.kotest.assertions.assertSoftly
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.StringReader
import org.apache.commons.configuration.ConversionException
import org.apache.commons.configuration.PropertiesConfiguration

private fun configFrom(text: String): EmuLinkerPropertiesConfig =
  object : EmuLinkerPropertiesConfig() {
    override fun loadConfiguration() {
      load(StringReader(text))
    }
  }

class EmuLinkerPropertiesConfigTest :
  FunSpec({
    test("splitList handles commas, escaped commas, escaped backslashes, and empty elements") {
      assertSoftly {
        EmuLinkerPropertiesConfig.splitList("1, 2 ,3").shouldContainExactly("1", "2", "3")
        EmuLinkerPropertiesConfig.splitList("a\\,b, c").shouldContainExactly("a,b", "c")
        EmuLinkerPropertiesConfig.splitList("a\\\\,b").shouldContainExactly("a\\", "b")
        EmuLinkerPropertiesConfig.splitList("a\\\\\\,b").shouldContainExactly("a\\,b")
        EmuLinkerPropertiesConfig.splitList("a\\\\\\\\,b").shouldContainExactly("a\\\\", "b")
        EmuLinkerPropertiesConfig.splitList("1,,2").shouldContainExactly("1", "", "2")
        EmuLinkerPropertiesConfig.splitList("a,,b,").shouldContainExactly("a", "", "b", "")
        EmuLinkerPropertiesConfig.splitList(",a").shouldContainExactly("", "a")
        EmuLinkerPropertiesConfig.splitList("single").shouldContainExactly("single")
        EmuLinkerPropertiesConfig.splitList("a\\").shouldContainExactly("a\\")
        EmuLinkerPropertiesConfig.splitList("a, b\\").shouldContainExactly("a", "b\\")
        EmuLinkerPropertiesConfig.splitList("C:\\\\dir\\\\file, other")
          .shouldContainExactly("C:\\\\dir\\\\file", "other")
        EmuLinkerPropertiesConfig.splitList("").shouldBeEmpty()
      }
    }

    test("unescapeCommas preserves escaped backslashes and leaves non-comma backslashes alone") {
      assertSoftly {
        EmuLinkerPropertiesConfig.unescapeCommas("Tokyo, Japan") shouldBe "Tokyo, Japan"
        EmuLinkerPropertiesConfig.unescapeCommas("Tokyo\\, Japan") shouldBe "Tokyo, Japan"
        EmuLinkerPropertiesConfig.unescapeCommas("a\\\\,b") shouldBe "a\\,b"
        EmuLinkerPropertiesConfig.unescapeCommas("a\\\\\\,b") shouldBe "a\\,b"
        EmuLinkerPropertiesConfig.unescapeCommas("a\\\\\\\\,b") shouldBe "a\\\\,b"
        EmuLinkerPropertiesConfig.unescapeCommas("C:\\\\Users\\\\foo") shouldBe "C:\\\\Users\\\\foo"
      }
    }

    test("loaded config round-trips backslash and comma sequences in strings and lists") {
      // In .properties syntax, PropertiesConfiguration.unescapeJava collapses \\ -> \ while
      // preserving \, so:
      //   a\,b     -> a\,b   (1 backslash before comma)
      //   a\\,b    -> a\,b   (1 backslash before comma)
      //   a\\\,b   -> a\\,b  (2 backslashes before comma)
      //   a\\\\,b  -> a\\,b  (2 backslashes before comma)
      //   a\\\\\,b -> a\\\,b (3 backslashes before comma)
      val config =
        configFrom(
          """
          list.basic=a, b, c
          list.escapedComma=a\,b, c
          list.twoSlashes=a\\,b
          list.threeSlashes=a\\\,b
          list.fourSlashes=a\\\\,b
          list.fiveSlashes=a\\\\\,b
          list.empties=a,,b,
          list.trailingSlash=a, b\\
          list.blank=
          """
            .trimIndent()
        )

      assertSoftly {
        config.getStringArray("list.basic").toList().shouldContainExactly("a", "b", "c")
        config.getString("list.basic") shouldBe "a, b, c"

        config.getStringArray("list.escapedComma").toList().shouldContainExactly("a,b", "c")
        config.getString("list.escapedComma") shouldBe "a,b, c"

        config.getStringArray("list.twoSlashes").toList().shouldContainExactly("a,b")
        config.getString("list.twoSlashes") shouldBe "a,b"

        config.getStringArray("list.threeSlashes").toList().shouldContainExactly("a\\", "b")
        config.getString("list.threeSlashes") shouldBe "a\\,b"

        config.getStringArray("list.fourSlashes").toList().shouldContainExactly("a\\", "b")
        config.getString("list.fourSlashes") shouldBe "a\\,b"

        config.getStringArray("list.fiveSlashes").toList().shouldContainExactly("a\\,b")
        config.getString("list.fiveSlashes") shouldBe "a\\,b"

        config.getStringArray("list.empties").toList().shouldContainExactly("a", "", "b", "")
        config.getStringArray("list.trailingSlash").toList().shouldContainExactly("a", "b\\")
        config.getStringArray("list.blank").shouldBeEmpty()
      }
    }

    test("getString unescapes once, leaves defaultValue untouched, and handles missing keys") {
      val config =
        configFrom(
          """
          escaped.backslash=a\\\\,b
          escaped.comma=Tokyo\, Japan
          blank=
          """
            .trimIndent()
        )

      assertSoftly {
        // 1-arg getString must not double-unescape (which would turn a\\,b -> a\,b -> a,b).
        config.getString("escaped.backslash") shouldBe "a\\,b"
        config.getString("escaped.backslash", "fallback") shouldBe "a\\,b"
        config.getString("escaped.comma") shouldBe "Tokyo, Japan"
        config.getString("blank", "fallback") shouldBe ""

        // 2-arg getString must not throw when missing (even with isThrowExceptionOnMissing = true)
        // and must not run unescapeCommas on defaultValue.
        config.getString("missing", "a\\,b") shouldBe "a\\,b"
        config.getString("missing", null).shouldBeNull()
      }

      val missingException = shouldThrow<NoSuchElementException> { config.getString("missing") }
      missingException.message shouldContain "'missing'"

      config.isThrowExceptionOnMissing = false
      config.getString("missing").shouldBeNull()
    }

    test("delimiterParsingOff keeps commas in plain values") {
      val config = PropertiesConfiguration()
      config.isDelimiterParsingDisabled = true
      config.load(StringReader("masterList.serverLocation=Tokyo, Japan"))

      config.getString("masterList.serverLocation") shouldBe "Tokyo, Japan"
    }

    test("shipped config loads and uses the list accessors") {
      val config = EmuLinkerPropertiesConfig()

      config.getString("masterList.serverName") shouldBe "Local Dev Server"
      config.getInt("server.maxPing") shouldBeGreaterThan 0
      // A missing list key is an empty list, as before.
      config.getStringArray("this.key.does.not.exist").shouldBeEmpty()
      // Typical list keys in the release configuration.
      EmuLinkerPropertiesConfig.splitList("1,2,3,4,5,6") shouldHaveSize 6
    }

    test("numbers and booleans still accept a trailing comma") {
      val config = configFrom("a=100,\nb=true,\nc=7, 8\nd=Tokyo, Japan\ne=\nf=false,\n")

      assertSoftly {
        config.getInt("a") shouldBe 100
        config.getInt("a", 5) shouldBe 100
        config.getInteger("a", null) shouldBe 100
        config.getInt("c") shouldBe 7
        config.getBoolean("b").shouldBeTrue()
        config.getBoolean("b", false).shouldBeTrue()
        config.getBoolean("b", null).shouldBeTrue()
        config.getBoolean("f").shouldBeFalse()
        config.getBoolean("f", true).shouldBeFalse()
        config.getBoolean("f", null).shouldBeFalse()
        config.getInt("missing", 42) shouldBe 42
        config.getInteger("missing", null).shouldBeNull()
        config.getBoolean("missing", true).shouldBeTrue()
        config.getBoolean("missing", null).shouldBeNull()
        val boxedDefault: Boolean? = true
        config.getBoolean("missing", boxedDefault).shouldBeTrue()
        config.getString("d") shouldBe "Tokyo, Japan"
        config.getStringArray("c").toList().shouldContainExactly("7", "8")
        config.getStringArray("e").shouldBeEmpty()
      }
      shouldThrow<NoSuchElementException> { config.getInt("missing") }
      shouldThrow<NoSuchElementException> { config.getBoolean("missing") }
    }

    test("ConversionException includes the offending key name for invalid and blank values") {
      val config =
        configFrom(
          """
          bad.int=notAnInt
          blank.int=
          bad.bool=notABool
          blank.bool=
          """
            .trimIndent()
        )

      assertSoftly {
        shouldThrow<ConversionException> { config.getInt("bad.int") }.message shouldContain
          "'bad.int'"
        shouldThrow<ConversionException> { config.getInt("bad.int", 5) }.message shouldContain
          "'bad.int'"
        shouldThrow<ConversionException> { config.getInteger("bad.int", 5) }.message shouldContain
          "'bad.int'"
        shouldThrow<ConversionException> { config.getInt("blank.int") }.message shouldContain
          "'blank.int'"
        shouldThrow<ConversionException> { config.getInt("blank.int", 5) }.message shouldContain
          "'blank.int'"
        shouldThrow<ConversionException> { config.getInteger("blank.int", null) }
          .message shouldContain "'blank.int'"

        shouldThrow<ConversionException> { config.getBoolean("bad.bool") }.message shouldContain
          "'bad.bool'"
        shouldThrow<ConversionException> { config.getBoolean("bad.bool", false) }
          .message shouldContain "'bad.bool'"
        shouldThrow<ConversionException> { config.getBoolean("bad.bool", null) }
          .message shouldContain "'bad.bool'"
        shouldThrow<ConversionException> { config.getBoolean("blank.bool") }.message shouldContain
          "'blank.bool'"
        shouldThrow<ConversionException> { config.getBoolean("blank.bool", false) }
          .message shouldContain "'blank.bool'"
        shouldThrow<ConversionException> { config.getBoolean("blank.bool", null) }
          .message shouldContain "'blank.bool'"
      }
    }
  })
