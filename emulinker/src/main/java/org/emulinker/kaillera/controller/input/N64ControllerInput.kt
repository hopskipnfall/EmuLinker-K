package org.emulinker.kaillera.controller.input

import io.netty.buffer.ByteBuf

/** Represents a parsed single frame of N64 controller input. */
class N64ControllerFrame(
  val buttonsHigh: Int,
  val buttonsLow: Int,
  val joystickX: Byte,
  val joystickY: Byte,
) {
  // High Byte buttons
  val a: Boolean
    get() = (buttonsHigh and 0x80) != 0

  val b: Boolean
    get() = (buttonsHigh and 0x40) != 0

  val z: Boolean
    get() = (buttonsHigh and 0x20) != 0

  val start: Boolean
    get() = (buttonsHigh and 0x10) != 0

  val dpadUp: Boolean
    get() = (buttonsHigh and 0x08) != 0

  val dpadDown: Boolean
    get() = (buttonsHigh and 0x04) != 0

  val dpadLeft: Boolean
    get() = (buttonsHigh and 0x02) != 0

  val dpadRight: Boolean
    get() = (buttonsHigh and 0x01) != 0

  // Low Byte buttons
  val l: Boolean
    get() = (buttonsLow and 0x20) != 0

  val r: Boolean
    get() = (buttonsLow and 0x10) != 0

  val cUp: Boolean
    get() = (buttonsLow and 0x08) != 0

  val cDown: Boolean
    get() = (buttonsLow and 0x04) != 0

  val cLeft: Boolean
    get() = (buttonsLow and 0x02) != 0

  val cRight: Boolean
    get() = (buttonsLow and 0x01) != 0

  override fun toString(): String {
    val buttons = buildList {
      if (start) add("Start")
      if (a) add("A")
      if (b) add("B")
      if (z) add("Z")
      if (l) add("L")
      if (r) add("R")
      if (dpadUp) add("D-Up")
      if (dpadDown) add("D-Down")
      if (dpadLeft) add("D-Left")
      if (dpadRight) add("D-Right")
      if (cUp) add("C-Up")
      if (cDown) add("C-Down")
      if (cLeft) add("C-Left")
      if (cRight) add("C-Right")
    }
    val buttonsStr = if (buttons.isNotEmpty()) buttons.joinToString("+") else "None"
    return "N64Frame{Buttons:$buttonsStr, Joy:($joystickX, $joystickY)}"
  }
}

/**
 * Parses unwrapped Kaillera game data payloads into N64 controller inputs.
 *
 * Each N64 action is 4 bytes in little-endian order:
 * [joystickY, joystickX, buttonsLow, buttonsHigh]. A game data payload contains one or more 4-byte
 * actions depending on the connection type (1 for LAN, 2 for Excellent, 3 for Good, etc.).
 */
class N64ControllerInputParser {
  /**
   * Parses the first N64 controller input frame from an unwrapped Kaillera game data payload.
   * Returns null if the payload is shorter than 4 bytes.
   */
  fun parse(data: ByteBuf): N64ControllerFrame? {
    if (data.readableBytes() < 4) return null
    val offset = data.readerIndex()
    return parseAt(data, offset)
  }

  /** Parses all 4-byte N64 controller frames contained in [data]. */
  fun parseAll(data: ByteBuf, bytesPerAction: Int = 4): List<N64ControllerFrame> {
    if (bytesPerAction < 4 || data.readableBytes() < bytesPerAction) return emptyList()
    val frames = mutableListOf<N64ControllerFrame>()
    var offset = data.readerIndex()
    val end = data.writerIndex()
    while (offset + bytesPerAction <= end) {
      frames.add(parseAt(data, offset))
      offset += bytesPerAction
    }
    return frames
  }

  /**
   * Returns whether any action in [data] has the Start button pressed, without allocating frame
   * objects on the game-data hot path.
   */
  fun hasStartPressed(data: ByteBuf, bytesPerAction: Int = 4): Boolean {
    if (bytesPerAction < 4 || data.readableBytes() < bytesPerAction) return false
    var offset = data.readerIndex()
    val end = data.writerIndex()
    while (offset + bytesPerAction <= end) {
      if ((data.getByte(offset + 3).toInt() and 0x10) != 0) return true
      offset += bytesPerAction
    }
    return false
  }

  private fun parseAt(data: ByteBuf, offset: Int): N64ControllerFrame {
    val b0 = data.getByte(offset)
    val b1 = data.getByte(offset + 1)
    val b2 = data.getByte(offset + 2).toInt() and 0xFF
    val b3 = data.getByte(offset + 3).toInt() and 0xFF
    return N64ControllerFrame(
      buttonsHigh = b3,
      buttonsLow = b2,
      joystickX = b1,
      joystickY = b0,
    )
  }
}
