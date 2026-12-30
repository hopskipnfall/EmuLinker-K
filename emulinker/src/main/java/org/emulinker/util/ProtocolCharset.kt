package org.emulinker.util

import java.nio.charset.Charset

/**
 * The character set used to encode and decode strings on the wire (user names, chat, game names,
 * ...).
 *
 * The server-wide default is set once at startup from `emulinker.charset`. Clients known to speak
 * UTF-8 (such as RMG-K) can be scoped per-packet via [withCharset] so a single server can talk
 * UTF-8 to modern clients and the configured legacy codepage to older Win32 clients at the same
 * time. Everything that needs the active charset reads [value]; nothing else should store its own
 * copy.
 */
object ProtocolCharset {
  private val UTF8_CLIENT_PREFIXES = listOf("RMG-K")

  @Volatile private var defaultCharset: Charset? = null
  @PublishedApi internal val threadOverride = ThreadLocal<Charset?>()

  /** The server-wide default charset, ignoring any thread-local override. */
  val defaultValue: Charset
    get() = checkNotNull(defaultCharset) { "ProtocolCharset has not been initialized." }

  /** The active charset for the current operation, or [defaultValue] if none is scoped. */
  val value: Charset
    get() = threadOverride.get() ?: defaultValue

  /** Called once at startup after the configuration has been read. */
  fun initialize(charset: Charset) {
    this.defaultCharset = charset
  }

  /** Overrides the default charset for a test. Production code must use [initialize]. */
  fun overrideForTesting(charset: Charset) {
    this.defaultCharset = charset
  }

  /** Returns [Charsets.UTF_8] if [clientType] is a known UTF-8 client, otherwise [defaultValue]. */
  fun forClient(clientType: String): Charset =
    if (UTF8_CLIENT_PREFIXES.any { clientType.startsWith(it, ignoreCase = true) }) {
      Charsets.UTF_8
    } else {
      defaultValue
    }

  /** Runs [block] with [ProtocolCharset.value] set to [charset] on the current thread. */
  inline fun <T> withCharset(charset: Charset, block: () -> T): T {
    val previous = threadOverride.get()
    if (previous == charset) return block()
    threadOverride.set(charset)
    return try {
      block()
    } finally {
      if (previous == null) threadOverride.remove() else threadOverride.set(previous)
    }
  }
}
