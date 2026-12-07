package org.emulinker.util

import org.apache.commons.configuration.ConversionException
import org.apache.commons.configuration.PropertiesConfiguration
import org.apache.commons.configuration.PropertyConverter

/**
 * Reads `emulinker.cfg` from the classpath.
 *
 * Commons Configuration splits every value on commas by default, which silently truncated plain
 * values such as `masterList.serverLocation=Tokyo, Japan` to `Tokyo`. List splitting is therefore
 * turned off and done only where a list is requested ([getStringArray]), with the same rules as
 * before: elements are separated by commas, whitespace around them is trimmed, and `\,` is a
 * literal comma.
 *
 * Only the `Int` and `Boolean` getters preserve trailing-comma tolerance; no production code
 * currently calls `getLong`, `getDouble`, or `getList`.
 */
open class EmuLinkerPropertiesConfig : PropertiesConfiguration() {
  init {
    isDelimiterParsingDisabled = true
    loadConfiguration()
    isThrowExceptionOnMissing = true
  }

  /** Loads the configuration. Overridable only so tests can supply their own text. */
  protected open fun loadConfiguration() {
    val url =
      requireNotNull(EmuLinkerPropertiesConfig::class.java.getResource("/emulinker.cfg")) {
        "emulinker.cfg was not found on the classpath"
      }
    load(url)
  }

  // AbstractConfiguration.getString(key) delegates to getString(key, null), so overriding only the
  // two-arg form unescapes once, leaves defaultValue untouched, and preserves
  // isThrowExceptionOnMissing behavior.
  override fun getString(key: String, defaultValue: String?): String? =
    super.getString(key, null)?.let(::unescapeCommas) ?: interpolate(defaultValue)

  override fun getStringArray(key: String): Array<String> =
    super.getStringArray(key).flatMap { splitList(it) }.toTypedArray()

  // Numbers and booleans used to be parsed from the first element of a comma separated value, so a
  // config with a stray trailing comma (`server.maxUsers=100,`) kept working. Keep accepting that.

  override fun getInt(key: String): Int = getInteger(key, null) ?: throw missing(key)

  override fun getInt(key: String, defaultValue: Int): Int = getInteger(key, null) ?: defaultValue

  override fun getInteger(key: String, defaultValue: Int?): Int? {
    val value = firstElement(key) ?: return defaultValue
    return try {
      PropertyConverter.toInteger(value)
    } catch (e: ConversionException) {
      throw ConversionException("'$key' doesn't map to an Integer object", e)
    }
  }

  // AbstractConfiguration.getBoolean(key) and getBoolean(key, boolean) both delegate to the boxed
  // overload, so overriding only this form covers all three (and avoids a Kotlin JVM-signature
  // clash with the primitive overload).
  override fun getBoolean(key: String, defaultValue: Boolean?): Boolean? {
    val value = firstElement(key) ?: return defaultValue
    return try {
      PropertyConverter.toBoolean(value)
    } catch (e: ConversionException) {
      throw ConversionException("'$key' doesn't map to a Boolean object", e)
    }
  }

  /** The first comma separated element of [key]'s value, or null if the key is not set. */
  private fun firstElement(key: String): String? =
    super.getString(key, null)?.let { splitList(it).firstOrNull() ?: "" }

  private fun missing(key: String) =
    NoSuchElementException("'$key' doesn't map to an existing object")

  companion object {
    /**
     * Unescapes backslash runs immediately preceding a comma: paired backslashes (`\\`) become
     * literal backslashes and an odd trailing backslash escapes the comma. Backslashes elsewhere
     * are left untouched.
     */
    internal fun unescapeCommas(value: String): String {
      if (!value.contains('\\')) return value
      val out = StringBuilder(value.length)
      var i = 0
      while (i < value.length) {
        val c = value[i]
        if (c == '\\') {
          val start = i
          while (i < value.length && value[i] == '\\') i++
          val backslashes = i - start
          if (i < value.length && value[i] == ',') {
            repeat(backslashes / 2) { out.append('\\') }
            out.append(',')
            i++
          } else {
            repeat(backslashes) { out.append('\\') }
          }
        } else {
          out.append(c)
          i++
        }
      }
      return out.toString()
    }

    /** Splits a list value on unescaped commas. An empty value is an empty list. */
    internal fun splitList(value: String): List<String> {
      if (value.isEmpty()) return emptyList()
      val result = mutableListOf<String>()
      val token = StringBuilder()
      var i = 0
      while (i < value.length) {
        when (val c = value[i]) {
          '\\' -> {
            val start = i
            while (i < value.length && value[i] == '\\') i++
            val backslashes = i - start
            if (i < value.length && value[i] == ',') {
              repeat(backslashes / 2) { token.append('\\') }
              if (backslashes % 2 == 1) {
                token.append(',')
              } else {
                result.add(token.toString().trim())
                token.setLength(0)
              }
              i++
            } else {
              repeat(backslashes) { token.append('\\') }
            }
          }
          ',' -> {
            result.add(token.toString().trim())
            token.setLength(0)
            i++
          }
          else -> {
            token.append(c)
            i++
          }
        }
      }
      result.add(token.toString().trim())
      return result
    }
  }
}
