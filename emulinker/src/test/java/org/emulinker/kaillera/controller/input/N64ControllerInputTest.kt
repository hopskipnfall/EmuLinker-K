package org.emulinker.kaillera.controller.input

import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withTests
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.netty.buffer.Unpooled

class N64ControllerInputTest :
  FunSpec({
    val parser = N64ControllerInputParser()

    test("parse single 4-byte action with no inputs") {
      val data = Unpooled.buffer(4).apply { writeZero(4) }

      val frame = parser.parse(data).shouldNotBeNull()
      assertSoftly(frame) {
        a.shouldBeFalse()
        start.shouldBeFalse()
        joystickX shouldBe 0.toByte()
        joystickY shouldBe 0.toByte()
      }

      data.release()
    }

    test("parse single 4-byte action with buttons and joystick") {
      // Layout: [joystickY, joystickX, buttonsLow, buttonsHigh]
      val data =
        Unpooled.buffer(4).apply {
          writeByte(-20) // joystickY
          writeByte(10) // joystickX
          writeByte(0x00) // buttonsLow
          writeByte(0x90) // buttonsHigh: A (0x80) + START (0x10)
        }

      val frame = parser.parse(data).shouldNotBeNull()
      assertSoftly(frame) {
        a.shouldBeTrue()
        start.shouldBeTrue()
        b.shouldBeFalse()
        joystickX shouldBe 10.toByte()
        joystickY shouldBe (-20).toByte()
      }

      data.release()
    }

    test("joystick values with bit 0x10 set do not falsely trigger Start") {
      val data =
        Unpooled.buffer(4).apply {
          writeByte(0x10) // joystickY = +16 (bit 0x10 set)
          writeByte(0x57) // joystickX = +87 (bit 0x10 set)
          writeByte(0x00) // buttonsLow
          writeByte(0xA0) // buttonsHigh: A (0x80) + Z (0x20), no Start
        }

      val frame = parser.parse(data).shouldNotBeNull()
      assertSoftly(frame) {
        start.shouldBeFalse()
        a.shouldBeTrue()
        z.shouldBeTrue()
        joystickX shouldBe 0x57.toByte()
        joystickY shouldBe 0x10.toByte()
      }

      data.release()
    }

    test("parseAll parses multiple 4-byte actions in a single payload") {
      val data =
        Unpooled.buffer(8).apply {
          // Frame 1: idle
          writeBytes(byteArrayOf(0x00, 0x00, 0x00, 0x00))
          // Frame 2: Start pressed, stick (X=5, Y=-5)
          writeBytes(byteArrayOf((-5).toByte(), 5, 0x00, 0x10))
        }

      val frames = parser.parseAll(data, bytesPerAction = 4)
      frames.size shouldBe 2
      frames[0].start.shouldBeFalse()
      assertSoftly(frames[1]) {
        start.shouldBeTrue()
        joystickX shouldBe 5.toByte()
        joystickY shouldBe (-5).toByte()
      }

      data.release()
    }

    test("parse invalid short packets") {
      for (len in 0..3) {
        val data = Unpooled.buffer(len).apply { writeZero(len) }
        parser.parse(data).shouldBeNull()
        parser.parseAll(data, bytesPerAction = 4) shouldBe emptyList()
        parser.hasStartPressed(data, bytesPerAction = 4).shouldBeFalse()
        data.release()
      }
    }

    test("parseAll and hasStartPressed respect non-zero readerIndex without mutating it") {
      val data =
        Unpooled.wrappedBuffer(
          byteArrayOf(
            0xFF.toByte(),
            0xFF.toByte(), // Prefix bytes before readerIndex
            0x00,
            0x00,
            0x00,
            0x00, // Frame 1: idle
            0x00,
            0x00,
            0x00,
            0x10, // Frame 2: Start
          )
        )
      data.readerIndex(2)

      val frames = parser.parseAll(data, bytesPerAction = 4)
      frames.size shouldBe 2
      frames[0].start.shouldBeFalse()
      frames[1].start.shouldBeTrue()
      parser.hasStartPressed(data, bytesPerAction = 4).shouldBeTrue()
      data.readerIndex() shouldBe 2

      data.release()
    }

    test(
      "parseAll and hasStartPressed ignore bytesPerAction smaller than 4 and trailing partial bytes"
    ) {
      val data = Unpooled.wrappedBuffer(byteArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x10))
      parser.parseAll(data, bytesPerAction = 2) shouldBe emptyList()
      parser.hasStartPressed(data, bytesPerAction = 2).shouldBeFalse()
      parser.parseAll(data, bytesPerAction = 4).size shouldBe 1
      parser.hasStartPressed(data, bytesPerAction = 4).shouldBeFalse()
      data.release()
    }

    test("toString formats frame state correctly") {
      val frame =
        N64ControllerFrame(
          buttonsHigh = 0x90, // A (0x80) + START (0x10)
          buttonsLow = 0x18, // R (0x10) + C-Up (0x08)
          joystickX = 15,
          joystickY = -30,
        )
      frame.toString() shouldBe "N64Frame{Buttons:Start+A+R+C-Up, Joy:(15, -30)}"
    }

    test("parse individual high-byte buttons") {
      val buttons =
        mapOf(
          0x80 to N64ControllerFrame::a,
          0x40 to N64ControllerFrame::b,
          0x20 to N64ControllerFrame::z,
          0x10 to N64ControllerFrame::start,
          0x08 to N64ControllerFrame::dpadUp,
          0x04 to N64ControllerFrame::dpadDown,
          0x02 to N64ControllerFrame::dpadLeft,
          0x01 to N64ControllerFrame::dpadRight,
        )

      buttons.forEach { (mask, property) ->
        val frame =
          N64ControllerFrame(buttonsHigh = mask, buttonsLow = 0, joystickX = 0, joystickY = 0)
        property.get(frame).shouldBeTrue()

        // Verify other buttons are false
        buttons
          .filterKeys { it != mask }
          .values
          .forEach { otherProp -> otherProp.get(frame).shouldBeFalse() }
      }
    }

    test("parse individual low-byte buttons") {
      val buttons =
        mapOf(
          0x20 to N64ControllerFrame::l,
          0x10 to N64ControllerFrame::r,
          0x08 to N64ControllerFrame::cUp,
          0x04 to N64ControllerFrame::cDown,
          0x02 to N64ControllerFrame::cLeft,
          0x01 to N64ControllerFrame::cRight,
        )

      buttons.forEach { (mask, property) ->
        val frame =
          N64ControllerFrame(buttonsHigh = 0, buttonsLow = mask, joystickX = 0, joystickY = 0)
        property.get(frame).shouldBeTrue()

        // Verify other buttons are false
        buttons
          .filterKeys { it != mask }
          .values
          .forEach { otherProp -> otherProp.get(frame).shouldBeFalse() }
      }
    }

    test("joystick boundary values") {
      val frameMin = N64ControllerFrame(0, 0, -128, -128)
      frameMin.joystickX shouldBe (-128).toByte()
      frameMin.joystickY shouldBe (-128).toByte()

      val frameMax = N64ControllerFrame(0, 0, 127, 127)
      frameMax.joystickX shouldBe 127.toByte()
      frameMax.joystickY shouldBe 127.toByte()
    }

    context("parse rmg-k Little-Endian controller inputs") {
      data class RmgKCase(
        val name: String,
        val bytes: ByteArray,
        val start: Boolean = false,
        val a: Boolean = false,
        val b: Boolean = false,
        val l: Boolean = false,
      )

      withTests(
        nameFn = { it.name },
        RmgKCase("no buttons", byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x00)),
        RmgKCase("Start pressed", byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x10), start = true),
        RmgKCase(
          "A + B pressed",
          byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0xC0.toByte()),
          a = true,
          b = true,
        ),
        RmgKCase("A pressed", byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x80.toByte()), a = true),
        RmgKCase("B pressed", byteArrayOf(0xFF.toByte(), 0x00, 0x00, 0x40), b = true),
        RmgKCase("L pressed", byteArrayOf(0xFF.toByte(), 0x00, 0x20, 0x00), l = true),
      ) { case ->
        val data = Unpooled.wrappedBuffer(case.bytes)
        val frame = parser.parse(data).shouldNotBeNull()
        assertSoftly(frame) {
          start shouldBe case.start
          a shouldBe case.a
          b shouldBe case.b
          l shouldBe case.l
        }
        data.release()
      }
    }
  })
