package org.emulinker.kaillera.access

import com.google.common.flogger.FluentLogger
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.URISyntaxException
import java.security.Security
import java.util.Locale
import java.util.StringTokenizer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.emulinker.config.RuntimeFlags
import org.emulinker.util.TaskScheduler
import org.emulinker.util.WildcardStringPattern

class AccessManager2(private val flags: RuntimeFlags, private val taskScheduler: TaskScheduler) :
  AccessManager {
  companion object {
    init {
      Security.setProperty("networkaddress.cache.ttl", "60")
      Security.setProperty("networkaddress.cache.negative.ttl", "60")
    }

    private val logger = FluentLogger.forEnclosingClass()

    /**
     * Makes [value] safe to write as a single line of access.cfg. Newlines and other control
     * characters are replaced with spaces so that user-supplied text (admin names, ban reasons) can
     * never start a new config line, and commas are replaced when [stripCommas] is set because they
     * delimit fields.
     */
    internal fun sanitizeForConfig(value: String, stripCommas: Boolean = false): String =
      value
        .map {
          when {
            it.isISOControl() || it == '\u2028' || it == '\u2029' -> ' '
            stripCommas && it == ',' -> ' '
            else -> it
          }
        }
        .joinToString("")
        .trim()
  }

  private var accessFile: File?
  private var lastLoadModifiedTime: Long = -1
  private val userList: MutableList<UserAccess> = CopyOnWriteArrayList()
  private val gameList: MutableList<GameAccess> = CopyOnWriteArrayList()
  private val emulatorList: MutableList<EmulatorAccess> = CopyOnWriteArrayList()
  private val addressList: MutableList<AddressAccess> = CopyOnWriteArrayList()
  private val tempBanList: MutableList<TempBan> = CopyOnWriteArrayList()
  private val tempAdminList: MutableList<TempAdmin> = CopyOnWriteArrayList()
  private val tempModeratorList: MutableList<TempModerator> = CopyOnWriteArrayList()
  private val tempElevatedList: MutableList<TempElevated> = CopyOnWriteArrayList()
  private val silenceList: MutableList<Silence> = CopyOnWriteArrayList()
  private val permaSilenceList: MutableList<SilenceAccess> = CopyOnWriteArrayList()

  private val timerTasks = mutableSetOf<ScheduledFuture<*>>()

  @Synchronized
  private fun checkReload() {
    val af = accessFile
    if (af != null && af.lastModified() > lastLoadModifiedTime) {
      loadAccess()
    }
  }

  @Synchronized
  private fun loadAccess() {
    val af = accessFile ?: return
    logger.atFine().log("Reloading permissions...")
    lastLoadModifiedTime = af.lastModified()
    userList.clear()
    gameList.clear()
    emulatorList.clear()
    addressList.clear()
    permaSilenceList.clear()
    try {
      BufferedReader(InputStreamReader(FileInputStream(af), flags.charset)).use { reader ->
        var line: String?
        while (reader.readLine().also { line = it } != null) {
          val currentLine = line!!
          if (
            currentLine.isBlank() || currentLine.startsWith("#") || currentLine.startsWith("//")
          ) {
            continue
          }
          // A single malformed line must not prevent the lines after it (e.g. bans) from loading.
          try {
            parseAccessLine(currentLine)
          } catch (e: Exception) {
            logger.atSevere().withCause(e).log("Failed to load access line: %s", currentLine)
          }
        }
      }
    } catch (e: IOException) {
      logger.atSevere().withCause(e).log("Failed to load access file")
    }
  }

  private fun parseAccessLine(line: String) {
    val st = StringTokenizer(line, ",")
    val tokenCount = st.countTokens()
    if (tokenCount < 2) {
      logger.atSevere().log("Failed to load access line, too few tokens: %s", line)
      return
    }
    val type = st.nextToken()
    // silence lines have the format `silence,<address>` (2 tokens total, 1 remaining after
    // type)
    // all other lines need at least 2 more tokens (3 total)
    if (type.lowercase() != "silence" && tokenCount < 3) {
      logger.atSevere().log("Failed to load access line, too few tokens: %s", line)
      return
    }
    when (type.lowercase()) {
      "user" -> userList.add(UserAccess(st))
      "game" -> gameList.add(GameAccess(st))
      "emulator" -> emulatorList.add(EmulatorAccess(st))
      "ipaddress" -> addressList.add(AddressAccess(st))
      "silence" -> permaSilenceList.add(SilenceAccess(st))
      else ->
        logger
          .atSevere()
          .log("Failed to load access line: %s. Unrecognized access type: %s", line, type)
    }
  }

  override fun addTempBan(
    addressPattern: String,
    duration: Duration,
    issuer: String?,
    reason: String?,
  ) {
    addTemporaryAttributeToList(tempBanList, TempBan(addressPattern, duration, issuer, reason))
  }

  override fun addTempAdmin(addressPattern: String, duration: Duration) {
    addTemporaryAttributeToList(tempAdminList, TempAdmin(addressPattern, duration))
  }

  override fun addTempModerator(addressPattern: String, duration: Duration) {
    addTemporaryAttributeToList(tempModeratorList, TempModerator(addressPattern, duration))
  }

  override fun addTempElevated(addressPattern: String, duration: Duration) {
    addTemporaryAttributeToList(tempElevatedList, TempElevated(addressPattern, duration))
  }

  override fun addSilenced(
    addressPattern: String,
    duration: Duration,
    issuer: String?,
    reason: String?,
  ) {
    addTemporaryAttributeToList(silenceList, Silence(addressPattern, duration, issuer, reason))
  }

  @Synchronized
  override fun addPermaBan(addressPattern: String, issuer: String?, reason: String?) {
    val file = accessFile ?: throw AccessException("The access file is not available.")
    try {
      val entry = buildList {
        add("# Permanent ban issued by ${sanitizeForConfig(issuer ?: "Unknown")}")
        if (reason != null) add("# Reason: ${sanitizeForConfig(reason)}")
        add("ipaddress,DENY,${sanitizeForConfig(addressPattern, stripCommas = true)}")
      }
      // The first matching ipaddress rule wins, and the shipped file ends with `ipaddress,ALLOW,*`,
      // so a ban appended after it would never apply. Insert ahead of the first ALLOW rule rather
      // than the first DENY rule so repeated bans append in chronological order and keep each ban's
      // comment header directly above its own DENY line.
      insertBeforeFirstAllowAddressRule(file, entry)
      loadAccess()
    } catch (e: IOException) {
      logger.atSevere().withCause(e).log("Failed to write to access file")
      throw AccessException("Could not write to the access file: ${e.message}", e)
    }
  }

  /**
   * Inserts [entry] into [file] before the first `ipaddress,ALLOW,` rule (or at the end if there is
   * none), leaving every other byte as it was.
   *
   * The file is rewritten in place rather than replaced by a temporary file: that keeps its
   * permissions and ownership, follows a symlink, and works for a bind-mounted single file. The
   * content is a few kilobytes written with a single call.
   */
  private fun insertBeforeFirstAllowAddressRule(file: File, entry: List<String>) {
    val original = file.readBytes()
    val eol = if (containsCrLf(original)) "\r\n" else "\n"
    val offset = findFirstAllowAddressRule(original)
    val prefixEnd = if (offset == -1) original.size else offset
    val leadingPrefix = buildString {
      if (offset == -1 && original.isNotEmpty() && original.last() != '\n'.code.toByte()) {
        append(eol)
      }
      if (!precededByBlankLine(original, prefixEnd)) {
        append(eol)
      }
    }
    val trailingSuffix = if (offset == -1) eol else eol + eol
    val block =
      (leadingPrefix + entry.joinToString(separator = eol) + trailingSuffix).toByteArray(
        flags.charset
      )

    val result =
      if (offset == -1) {
        original + block
      } else {
        original.copyOfRange(0, offset) + block + original.copyOfRange(offset, original.size)
      }
    file.writeBytes(result)
  }

  private fun containsCrLf(bytes: ByteArray): Boolean =
    bytes.indices.any {
      it > 0 && bytes[it] == '\n'.code.toByte() && bytes[it - 1] == '\r'.code.toByte()
    }

  private fun precededByBlankLine(bytes: ByteArray, end: Int): Boolean {
    if (end == 0) return true
    if (bytes[end - 1] != '\n'.code.toByte()) return false
    var i = end - 2
    if (i >= 0 && bytes[i] == '\r'.code.toByte()) i--
    while (i >= 0 && bytes[i] != '\n'.code.toByte()) {
      val b = bytes[i]
      if (b != ' '.code.toByte() && b != '\t'.code.toByte()) return false
      i--
    }
    return true
  }

  /** Byte offset of the start of the first `ipaddress,ALLOW,` rule, or -1 if there is none. */
  private fun findFirstAllowAddressRule(bytes: ByteArray): Int {
    var lineStart = 0
    while (lineStart < bytes.size) {
      val newline = bytes.indexOf('\n'.code.toByte(), lineStart)
      val lineEnd = if (newline == -1) bytes.size else newline
      if (isAddressAllowRule(bytes, lineStart, lineEnd)) return lineStart
      if (newline == -1) return -1
      lineStart = newline + 1
    }
    return -1
  }

  /**
   * Checks whether `bytes[start, end)` matches an `ipaddress,ALLOW,<pattern>` rule under the same
   * comma-delimited tokenization as [parseAccessLine] and [AddressAccess].
   */
  private fun isAddressAllowRule(bytes: ByteArray, start: Int, end: Int): Boolean {
    val lineEnd = if (end > start && bytes[end - 1] == '\r'.code.toByte()) end - 1 else end
    var pos = start
    while (pos < lineEnd && bytes[pos] == ','.code.toByte()) pos++
    val typeStart = pos
    while (pos < lineEnd && bytes[pos] != ','.code.toByte()) pos++
    if (!matchesAsciiIgnoreCase(bytes, typeStart, pos, "ipaddress")) return false

    while (pos < lineEnd && bytes[pos] == ','.code.toByte()) pos++
    val actionStart = pos
    while (pos < lineEnd && bytes[pos] != ','.code.toByte()) pos++
    if (!matchesAsciiIgnoreCase(bytes, actionStart, pos, "allow")) return false

    while (pos < lineEnd && bytes[pos] == ','.code.toByte()) pos++
    val patternStart = pos
    while (pos < lineEnd && bytes[pos] != ','.code.toByte()) pos++
    if (pos == patternStart) return false

    while (pos < lineEnd && bytes[pos] == ','.code.toByte()) pos++
    return pos == lineEnd
  }

  private fun matchesAsciiIgnoreCase(
    bytes: ByteArray,
    start: Int,
    end: Int,
    expectedLower: String,
  ): Boolean {
    if (end - start != expectedLower.length) return false
    for (i in expectedLower.indices) {
      val b = bytes[start + i].toInt() and 0xFF
      val lower = if (b in 'A'.code..'Z'.code) b + ('a'.code - 'A'.code) else b
      if (lower != expectedLower[i].code) return false
    }
    return true
  }

  private fun ByteArray.indexOf(value: Byte, from: Int): Int {
    for (i in from until size) if (this[i] == value) return i
    return -1
  }

  @Synchronized
  override fun addPermaMute(addressPattern: String, issuer: String?, reason: String?) {
    val file = accessFile ?: throw AccessException("The access file is not available.")
    try {
      java.io.OutputStreamWriter(java.io.FileOutputStream(file, true), flags.charset).use { writer
        ->
        writer.appendLine()
        writer.appendLine("# Permanent silence issued by ${sanitizeForConfig(issuer ?: "Unknown")}")
        if (reason != null) writer.appendLine("# Reason: ${sanitizeForConfig(reason)}")
        writer.appendLine("silence,${sanitizeForConfig(addressPattern, stripCommas = true)}")
      }
      loadAccess()
    } catch (e: IOException) {
      logger.atSevere().withCause(e).log("Failed to write to access file")
      throw AccessException("Could not write to the access file: ${e.message}", e)
    }
  }

  override fun getTempBan(address: InetAddress): TempBan? {
    checkReload()
    val userAddress = address.hostAddress
    return tempBanList.firstOrNull { it.matches(userAddress) && !it.isExpired }
  }

  override fun getSilence(address: InetAddress): Silence? {
    checkReload()
    val userAddress = address.hostAddress
    return silenceList.firstOrNull { it.matches(userAddress) && !it.isExpired }
  }

  private fun <T : TemporaryAttribute> addTemporaryAttributeToList(
    list: MutableList<T>,
    attribute: T,
  ) {
    logger.atInfo().log("Adding temporary attribute: %s", attribute)
    list.add(attribute)

    taskScheduler.schedule(delay = attribute.duration) {
      list.remove(attribute)
      logger.atInfo().log("Removing temporary attribute: %s", attribute)
    }
  }

  @Synchronized
  override fun getAnnouncement(address: InetAddress): String? {
    checkReload()
    val userAddress = address.hostAddress
    return userList.firstOrNull { it.matches(userAddress) }?.message
  }

  @Synchronized
  override fun getAccess(address: InetAddress): Int {
    checkReload()
    val userAddress = address.hostAddress
    val configured =
      userList.firstOrNull { it.matches(userAddress) }?.access ?: AccessManager.ACCESS_NORMAL
    val temporary =
      when {
        tempAdminList.any { it.matches(userAddress) && !it.isExpired } -> AccessManager.ACCESS_ADMIN
        tempModeratorList.any { it.matches(userAddress) && !it.isExpired } ->
          AccessManager.ACCESS_MODERATOR
        tempElevatedList.any { it.matches(userAddress) && !it.isExpired } ->
          AccessManager.ACCESS_ELEVATED
        else -> return configured
      }
    // A temporary grant can raise someone's access but must never lower it (a configured
    // SUPERADMIN given /tempelevated would otherwise be demoted until it expired).
    return maxOf(configured, temporary)
  }

  @Synchronized
  override fun clearTemp(address: InetAddress, clearAll: Boolean): Boolean {
    val userAddress = address.hostAddress
    var found = false
    for (silence in silenceList) {
      if (silence.matches(userAddress)) {
        silenceList.remove(silence)
        found = true
      }
    }
    for (tempBan in tempBanList) {
      if (tempBan.matches(userAddress) && !tempBan.isExpired) {
        tempBanList.remove(tempBan)
        found = true
      }
    }
    if (clearAll) {
      for (tempElevated in tempElevatedList) {
        if (tempElevated.matches(userAddress)) {
          tempElevatedList.remove(tempElevated)
          found = true
        }
      }
      for (tempModerator in tempModeratorList) {
        if (tempModerator.matches(userAddress)) {
          tempModeratorList.remove(tempModerator)
          found = true
        }
      }
      for (tempAdmin in tempAdminList) {
        if (tempAdmin.matches(userAddress)) {
          tempAdminList.remove(tempAdmin)
          found = true
        }
      }
    }
    return found
  }

  @Synchronized
  override fun isSilenced(address: InetAddress): Boolean {
    checkReload()
    val userAddress = address.hostAddress
    for (silence in silenceList) {
      if (silence.matches(userAddress) && !silence.isExpired) return true
    }
    for (silence in permaSilenceList) {
      if (silence.matches(userAddress)) return true
    }
    return false
  }

  @Synchronized
  override fun isAddressAllowed(address: InetAddress): Boolean {
    checkReload()
    val userAddress = address.hostAddress
    for (tempBan in tempBanList) {
      if (tempBan.matches(userAddress) && !tempBan.isExpired) return false
    }
    for (addressAccess in addressList) {
      if (addressAccess.matches(userAddress)) return addressAccess.access
    }
    return true
  }

  @Synchronized
  override fun isEmulatorAllowed(emulator: String): Boolean {
    checkReload()
    return emulatorList.firstOrNull { it.matches(emulator) }?.access ?: true
  }

  @Synchronized
  override fun isGameAllowed(game: String): Boolean {
    checkReload()
    return gameList.firstOrNull { it.matches(game) }?.access ?: true
  }

  private class UserAccess(st: StringTokenizer) {
    private var hostNames: MutableList<String>
    private var resolvedAddresses: List<String>
    var access = 0
      private set

    var message: String? = null
      private set

    fun refreshDNS() {
      // Resolve without holding the lock: a slow resolver must not block [matches], which is called
      // while handling packets.
      val resolved = hostNames.mapNotNull { hostname ->
        try {
          InetAddress.getByName(hostname).hostAddress
        } catch (e: Exception) {
          logger
            .atWarning()
            .atMostEvery(1, TimeUnit.HOURS)
            .withCause(e)
            .log("Failed to resolve DNS entry to an address: %s", hostname)
          null
        }
      }
      synchronized(this) { resolvedAddresses = resolved }
    }

    private var patterns: MutableList<WildcardStringPattern>

    @Synchronized
    fun matches(address: String): Boolean =
      patterns.any { it.match(address) } || resolvedAddresses.any { it == address }

    init {
      if (st.countTokens() !in 2..3) {
        throw Exception("Wrong number of tokens: " + st.countTokens())
      }
      val accessStr = st.nextToken().lowercase(Locale.getDefault())
      access =
        when (accessStr) {
          "normal" -> AccessManager.ACCESS_NORMAL
          "elevated" -> AccessManager.ACCESS_ELEVATED
          "moderator" -> AccessManager.ACCESS_MODERATOR
          "admin" -> AccessManager.ACCESS_ADMIN
          "superadmin" -> AccessManager.ACCESS_SUPERADMIN
          else -> throw AccessException("Unrecognized access token: $accessStr")
        }
      hostNames = ArrayList()
      resolvedAddresses = ArrayList()
      patterns = ArrayList()
      val s = st.nextToken().lowercase(Locale.getDefault())
      val pt = StringTokenizer(s, "|")
      while (pt.hasMoreTokens()) {
        val pat = pt.nextToken().lowercase(Locale.getDefault())
        if (pat.startsWith("dns:")) {
          if (pat.length <= 5) throw AccessException("Malformatted DNS entry: $s")
          hostNames.add(pat.substring(4))
        } else {
          patterns.add(WildcardStringPattern(pat))
        }
      }
      refreshDNS()
      if (st.hasMoreTokens()) message = st.nextToken()
    }
  }

  private class AddressAccess(st: StringTokenizer) {
    private var hostNames: MutableList<String>
    private var resolvedAddresses: List<String>
    var access = false
      private set

    fun refreshDNS() {
      // Resolve without holding the lock; see [UserAccess.refreshDNS].
      val resolved = mutableListOf<String>()
      for (hostName in hostNames) {
        try {
          resolved.add(InetAddress.getByName(hostName).hostAddress)
        } catch (e: Exception) {
          logger
            .atFine()
            .withCause(e)
            .log("Failed to resolve DNS entry to an address: %s", hostName)
        }
      }
      synchronized(this) { resolvedAddresses = resolved }
    }

    private var patterns: MutableList<WildcardStringPattern>

    @Synchronized
    fun matches(address: String): Boolean {
      for (pattern in patterns) {
        if (pattern.match(address)) return true
      }
      for (resolvedAddress in resolvedAddresses) {
        if (resolvedAddress == address) return true
      }
      return false
    }

    init {
      if (st.countTokens() != 2) throw Exception("Wrong number of tokens: " + st.countTokens())
      val accessStr = st.nextToken().lowercase(Locale.getDefault())
      access =
        when (accessStr) {
          "allow" -> true
          "deny" -> false
          else -> throw AccessException("Unrecognized access token: $accessStr")
        }
      hostNames = ArrayList()
      resolvedAddresses = ArrayList()
      patterns = ArrayList()
      val s = st.nextToken().lowercase(Locale.getDefault())
      val pt = StringTokenizer(s, "|")
      while (pt.hasMoreTokens()) {
        val pat = pt.nextToken().lowercase(Locale.getDefault())
        if (pat.startsWith("dns:")) {
          if (pat.length <= 5) throw AccessException("Malformatted DNS entry: $s")
          hostNames.add(pat.substring(4))
        } else {
          patterns.add(WildcardStringPattern(pat))
        }
      }
      refreshDNS()
    }
  }

  private class EmulatorAccess(st: StringTokenizer) {
    var access = false
      private set

    private var patterns: MutableList<WildcardStringPattern>

    fun matches(emulator: String): Boolean {
      for (pattern in patterns) {
        if (pattern.match(emulator.lowercase(Locale.getDefault()))) return true
      }
      return false
    }

    init {
      if (st.countTokens() != 2) throw Exception("Wrong number of tokens: " + st.countTokens())
      val accessStr = st.nextToken().lowercase(Locale.getDefault())
      access =
        when (accessStr) {
          "allow" -> true
          "deny" -> false
          else -> throw AccessException("Unrecognized access token: $accessStr")
        }
      patterns = ArrayList()
      val s = st.nextToken().lowercase(Locale.getDefault())
      val pt = StringTokenizer(s, "|")
      while (pt.hasMoreTokens()) {
        patterns.add(WildcardStringPattern(pt.nextToken().lowercase(Locale.getDefault())))
      }
    }
  }

  private class GameAccess(st: StringTokenizer) {
    var access = false
      private set

    private var patterns: MutableList<WildcardStringPattern>

    fun matches(game: String): Boolean {
      for (pattern in patterns) {
        if (pattern.match(game.lowercase(Locale.getDefault()))) return true
      }
      return false
    }

    init {
      if (st.countTokens() != 2) throw Exception("Wrong number of tokens: " + st.countTokens())
      val accessStr = st.nextToken().lowercase(Locale.getDefault())
      access =
        when (accessStr) {
          "allow" -> true
          "deny" -> false
          else -> throw AccessException("Unrecognized access token: $accessStr")
        }
      patterns = ArrayList()
      val s = st.nextToken().lowercase(Locale.getDefault())
      val pt = StringTokenizer(s, "|")
      while (pt.hasMoreTokens()) {
        patterns.add(WildcardStringPattern(pt.nextToken().lowercase(Locale.getDefault())))
      }
    }
  }

  private class SilenceAccess(st: StringTokenizer) {
    private var hostNames: MutableList<String>
    private var resolvedAddresses: List<String>

    fun refreshDNS() {
      // Resolve without holding the lock; see [UserAccess.refreshDNS].
      val resolved = mutableListOf<String>()
      for (hostName in hostNames) {
        try {
          resolved.add(InetAddress.getByName(hostName).hostAddress)
        } catch (e: Exception) {
          logger
            .atFine()
            .withCause(e)
            .log("Failed to resolve DNS entry to an address: %s", hostName)
        }
      }
      synchronized(this) { resolvedAddresses = resolved }
    }

    private var patterns: MutableList<WildcardStringPattern>

    @Synchronized
    fun matches(address: String): Boolean {
      for (pattern in patterns) {
        if (pattern.match(address)) return true
      }
      for (resolvedAddress in resolvedAddresses) {
        if (resolvedAddress == address) return true
      }
      return false
    }

    init {
      if (st.countTokens() != 1) throw Exception("Wrong number of tokens: " + st.countTokens())
      hostNames = ArrayList()
      resolvedAddresses = ArrayList()
      patterns = ArrayList()
      val s = st.nextToken().lowercase(Locale.getDefault())
      val pt = StringTokenizer(s, "|")
      while (pt.hasMoreTokens()) {
        val pat = pt.nextToken().lowercase(Locale.getDefault())
        if (pat.startsWith("dns:")) {
          if (pat.length <= 5) throw AccessException("Malformatted DNS entry: $s")
          hostNames.add(pat.substring(4))
        } else {
          patterns.add(WildcardStringPattern(pat))
        }
      }
      refreshDNS()
    }
  }

  init {
    val url = AccessManager2::class.java.getResource("/access.cfg")
    requireNotNull(url) { "Resource not found: /access.conf" }
    val af =
      try {
        File(url.toURI())
      } catch (e: URISyntaxException) {
        throw IllegalStateException("Could not parse URI", e)
      }
    accessFile = af
    if (!af.exists()) {
      throw IllegalStateException(FileNotFoundException("Resource not found: /access.conf"))
    }
    if (!af.canRead()) {
      throw IllegalStateException(FileNotFoundException("Can not read: /access.conf"))
    }
    loadAccess()

    timerTasks.add(
      taskScheduler.scheduleRepeating(
        initialDelay = 1.minutes,
        period = 1.minutes,
        taskName = "Refresh DNS",
      ) {
        userList.forEach { it.refreshDNS() }
        addressList.forEach { it.refreshDNS() }
        permaSilenceList.forEach { it.refreshDNS() }
      }
    )
  }

  override fun close() {
    timerTasks.forEach { it.cancel(/* mayInterruptIfRunning= */ false) }
  }
}
