package org.emulinker.kaillera.controller.v086.action

import com.google.common.flogger.FluentLogger
import io.netty.util.NetUtil
import java.net.InetAddress
import java.util.Locale
import java.util.Scanner
import kotlin.time.Duration.Companion.minutes
import org.emulinker.kaillera.access.AccessException
import org.emulinker.kaillera.access.AccessManager
import org.emulinker.kaillera.controller.messaging.MessageFormatException
import org.emulinker.kaillera.controller.v086.V086ClientHandler
import org.emulinker.kaillera.controller.v086.protocol.Chat
import org.emulinker.kaillera.controller.v086.protocol.InformationMessage
import org.emulinker.kaillera.model.KailleraServer
import org.emulinker.kaillera.model.KailleraUser
import org.emulinker.kaillera.model.exception.ActionException
import org.emulinker.kaillera.model.impl.Trivia
import org.emulinker.util.EmuLang
import org.emulinker.util.EmuUtil
import org.emulinker.util.EmuUtil.toSimpleUtcDatetime
import org.emulinker.util.WildcardStringPattern

class AdminCommandAction : V086Action<Chat> {
  override fun toString() = "AdminCommandAction"

  fun isValidCommand(chat: String): Boolean {
    return when {
      chat.startsWith(COMMAND_ANNOUNCE) ||
        chat.startsWith(COMMAND_ANNOUNCEGAME) ||
        chat.startsWith(COMMAND_BAN) ||
        chat.startsWith(COMMAND_CLEAR) ||
        chat.startsWith(COMMAND_CLOSEGAME) ||
        chat.startsWith(COMMAND_FINDGAME) ||
        chat.startsWith(COMMAND_FINDUSER) ||
        chat.startsWith(COMMAND_HELP) ||
        chat.startsWith(COMMAND_KICK) ||
        chat.startsWith(COMMAND_SILENCE) ||
        chat.startsWith(COMMAND_STEALTH) ||
        chat.startsWith(COMMAND_TEMPADMIN) ||
        chat.startsWith(COMMAND_TEMPELEVATED) ||
        chat.startsWith(COMMAND_TEMPMODERATOR) ||
        chat.startsWith(COMMAND_TRIVIA) ||
        chat.startsWith(COMMAND_VERSION) ||
        chat.startsWith(COMMAND_PERMABAN) ||
        chat.startsWith(COMMAND_PERMAMUTE) ||
        chat.startsWith(COMMAND_INFO) -> true
      else -> false
    }
  }

  @Throws(FatalActionException::class)
  override fun performAction(chatMessage: Chat, clientHandler: V086ClientHandler) {
    val chat: String = chatMessage.message
    val server = clientHandler.controller.server
    val accessManager = server.accessManager
    val user = clientHandler.user
    if (
      accessManager.getAccess(clientHandler.connectRemoteSocketAddress.address) <
        AccessManager.ACCESS_ADMIN
    ) {
      if (
        chat.startsWith(COMMAND_SILENCE) ||
          chat.startsWith(COMMAND_KICK) ||
          chat.startsWith(COMMAND_HELP) ||
          chat.startsWith(COMMAND_FINDUSER) ||
          (chat.startsWith(COMMAND_VERSION) &&
            accessManager.getAccess(clientHandler.connectRemoteSocketAddress.address) >
              AccessManager.ACCESS_ELEVATED)
      ) {
        // SF MOD - Moderators can silence and Kick
        // DO NOTHING
      } else {
        try {
          clientHandler.send(
            InformationMessage(0, "server", "Admin Command Error: You are not an admin!")
          )
        } catch (e: MessageFormatException) {}
        throw FatalActionException("Admin Command Denied: $user does not have Admin access: $chat")
      }
    }
    logger.atInfo().log("%s: Admin Command: %s", user, chat)
    try {
      when {
        chat.startsWith(COMMAND_HELP) -> {
          processHelp(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_FINDUSER) -> {
          processFindUser(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_FINDGAME) -> {
          processFindGame(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_CLOSEGAME) -> {
          processCloseGame(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_KICK) -> {
          processKick(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_BAN) -> {
          processBan(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_TEMPELEVATED) -> {
          processTempElevated(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_TEMPMODERATOR) -> {
          processTempModerator(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_SILENCE) -> {
          processSilence(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_ANNOUNCEGAME) -> {
          processGameAnnounce(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_ANNOUNCE) -> {
          processAnnounce(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_TEMPADMIN) -> {
          processTempAdmin(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_VERSION) -> {
          processVersion(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_CLEAR) -> {
          processClear(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_STEALTH) -> {
          processStealth(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_TRIVIA) -> {
          processTrivia(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_PERMABAN) -> {
          processPermaBan(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_PERMAMUTE) -> {
          processPermaMute(chat, server, user, clientHandler)
        }
        chat.startsWith(COMMAND_INFO) -> {
          processInfo(chat, server, user, clientHandler)
        }
        else -> throw ActionException("Invalid Command: $chat")
      }
    } catch (e: ActionException) {
      logger.atSevere().withCause(e).log("Admin Command Failed: %s: %s", user, chat)
      try {
        clientHandler.send(
          InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.Failed", e.message))
        )
      } catch (e2: MessageFormatException) {
        logger.atSevere().withCause(e2).log("Failed to construct InformationMessage message")
      }
    } catch (e: MessageFormatException) {
      logger.atSevere().withCause(e).log("Failed to construct message")
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processHelp(
    message: String?,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.accessLevel == AccessManager.ACCESS_MODERATOR) return
    // clientHandler.send(InformationMessage(clientHandler.getNextMessageNumber(), "server",
    // EmuLang.getString("AdminCommandAction.AdminCommands")));
    // try { Thread.sleep(20); } catch(Exception e) {}
    clientHandler!!.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpVersion"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpKick"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpSilence"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpBan"))
    )
    if (admin.accessLevel == AccessManager.ACCESS_ADMIN) {
      clientHandler.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpClear"))
      )
    }
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpCloseGame"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpAnnounce"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpAnnounceAll"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpAnnounceGame"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpFindUser"))
    )
    clientHandler.send(
      InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpFindGame"))
    )
    clientHandler.send(
      InformationMessage(
        0,
        "server",
        "/triviaon to start the trivia bot- /triviapause to pause the bot- /triviaresume to resume the bot after pause- /triviasave to save the bot's scores- /triviatime <#> to change the question delay",
      )
    )
    clientHandler.send(
      InformationMessage(
        0,
        "server",
        "/triviaoff to stop the bot- /triviascores to show top 3 scores- /triviawin to show a winner- /triviaupdate <IP Address> <New IP Address> to update ip address",
      )
    )
    clientHandler.send(
      InformationMessage(0, "server", "/stealthon /stealthoff to join a room invisibly.")
    )
    if (admin.accessLevel == AccessManager.ACCESS_SUPERADMIN) {
      clientHandler.send(
        InformationMessage(
          0,
          "server",
          "/tempelevated <UserID> <min> to give a user temporary elevated access.",
        )
      )
      clientHandler.send(
        InformationMessage(
          0,
          "server",
          "/tempmoderator <UserID> <min> to give a user temporary moderator access.",
        )
      )
      clientHandler.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.HelpTempAdmin"))
      )
      clientHandler.send(
        InformationMessage(
          0,
          "server",
          "/clear <IP Address> to remove any temp ban, silence, elevated, moderator or admin.",
        )
      )
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processFindUser(
    message: String?,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val space = message!!.indexOf(' ')
    if (space < 0) throw ActionException(EmuLang.getString("AdminCommandAction.FindUserError"))
    var foundCount = 0
    val str = message.substring(space + 1)
    // WildcardStringPattern pattern = new WildcardStringPattern
    for (user in server.usersMap.values) {
      if (!user.loggedIn) continue
      if (user.name!!.lowercase(Locale.getDefault()).contains(str.lowercase(Locale.getDefault()))) {
        var msg =
          "UserID: ${user.id}, IP: ${user.connectSocketAddress.address.hostAddress}, Nick: <${user.name}>, Access: ${user.accessStr}"
        msg +=
          if (user.game == null) "" else ", GameID: ${user.game!!.id}, Game: ${user.game!!.romName}"

        clientHandler!!.send(InformationMessage(0, "server", msg))
        foundCount++
      }
    }
    if (foundCount == 0)
      clientHandler!!.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.NoUsersFound"))
      )
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processFindGame(
    message: String?,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val space = message!!.indexOf(' ')
    if (space < 0) throw ActionException(EmuLang.getString("AdminCommandAction.FindGameError"))
    var foundCount = 0
    val pattern = WildcardStringPattern(message.substring(space + 1))
    for (game in server.gamesMap.values) {
      if (pattern.match(game.romName)) {
        val sb = StringBuilder()
        sb.append("GameID: ")
        sb.append(game.id)
        sb.append(", Owner: <")
        sb.append(game.owner.name)
        sb.append(">, Game: ")
        sb.append(game.romName)
        clientHandler!!.send(InformationMessage(0, "server", sb.toString()))
        foundCount++
      }
    }
    if (foundCount == 0)
      clientHandler!!.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.NoGamesFound"))
      )
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processSilence(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val minutes = scanner.nextInt()
      if (minutes <= 0) throw ActionException("The number of minutes must be at least 1.")
      val reasonStr =
        if (scanner.hasNext()) {
          val sb = java.lang.StringBuilder()
          while (scanner.hasNext()) {
            sb.append(scanner.next()).append(" ")
          }
          sb.toString().trim()
        } else null

      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", +userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotSilenceSelf"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotSilenceAdmin"))
      if (
        access == AccessManager.ACCESS_MODERATOR &&
          admin.accessLevel == AccessManager.ACCESS_MODERATOR
      )
        throw ActionException("You cannot silence a moderator if you're not an admin!")
      if (admin.accessLevel == AccessManager.ACCESS_MODERATOR) {
        if (server.accessManager.isSilenced(user.socketAddress!!.address))
          throw ActionException(
            "This User has already been Silenced.  Please wait until his time expires."
          )
        if (minutes > 15) throw ActionException("Moderators can only silence up to 15 minutes!")
      }
      server.accessManager.addSilenced(
        user.connectSocketAddress.address.hostAddress,
        minutes.minutes,
        admin.name,
        reasonStr,
      )
      server.announce(
        EmuLang.getString("AdminCommandAction.Silenced", minutes, user.name),
        false,
        null,
      )
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.SilenceError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processKick(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotKickSelf"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access == AccessManager.ACCESS_MODERATOR &&
          admin.accessLevel == AccessManager.ACCESS_MODERATOR
      )
        throw ActionException("You cannot kick a moderator if you're not an admin!")
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotKickAdmin"))
      user.quit(EmuLang.getString("AdminCommandAction.QuitKicked"))
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.KickError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processCloseGame(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val gameID = scanner.nextInt()
      val game =
        server.getGame(gameID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.GameNotFound", gameID))
      val owner = game.owner
      val access = server.accessManager.getAccess(owner.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN &&
          admin.accessLevel != AccessManager.ACCESS_SUPERADMIN &&
          owner.loggedIn
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotCloseAdminGame"))
      owner.quitGame()
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.CloseGameError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processBan(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val minutes = scanner.nextInt()
      if (minutes <= 0) throw ActionException("The number of minutes must be at least 1.")
      val reasonStr =
        if (scanner.hasNext()) {
          val sb = java.lang.StringBuilder()
          while (scanner.hasNext()) {
            sb.append(scanner.next()).append(" ")
          }
          sb.toString().trim()
        } else null

      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotBanSelf"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.CanNotBanAdmin"))
      server.announce(
        EmuLang.getString("AdminCommandAction.Banned", minutes, user.name),
        false,
        null,
      )
      // Record the ban before kicking so the user cannot reconnect in between.
      server.accessManager.addTempBan(
        user.connectSocketAddress.address.hostAddress,
        minutes.minutes,
        admin.name,
        reasonStr,
      )
      user.quit(EmuLang.getString("AdminCommandAction.QuitBanned"))
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.BanError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processTempElevated(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.accessLevel != AccessManager.ACCESS_SUPERADMIN) {
      throw ActionException("Only SUPER ADMIN's can give Temp Elevated Status!")
    }
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val minutes = scanner.nextInt()
      if (minutes <= 0) throw ActionException("The number of minutes must be at least 1.")
      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.AlreadyAdmin"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.UserAlreadyAdmin"))
      else if (access == AccessManager.ACCESS_ELEVATED)
        throw ActionException("User is already elevated.")
      server.accessManager.addTempElevated(
        user.connectSocketAddress.address.hostAddress,
        minutes.minutes,
      )
      server.announce(
        "Temp Elevated Granted: " + user.name + " for " + minutes + "min",
        false,
        null,
      )
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("Temp Elevated Error."))
    }
  }

  // new superadmin command /tempmoderator
  @Throws(ActionException::class, MessageFormatException::class)
  private fun processTempModerator(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.accessLevel != AccessManager.ACCESS_SUPERADMIN) {
      throw ActionException("Only SUPER ADMIN's can give Temp Moderator Status!")
    }
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val minutes = scanner.nextInt()
      if (minutes <= 0) throw ActionException("The number of minutes must be at least 1.")
      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.AlreadyAdmin"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.UserAlreadyAdmin"))
      else if (access == AccessManager.ACCESS_MODERATOR)
        throw ActionException("User is already moderator.")
      server.accessManager.addTempModerator(
        user.connectSocketAddress.address.hostAddress,
        minutes.minutes,
      )
      server.announce(
        "Temp Moderator Granted: " + user.name + " for " + minutes + "min.",
        false,
        null,
      )
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("Temp Moderator Error."))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processTempAdmin(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.accessLevel != AccessManager.ACCESS_SUPERADMIN) {
      throw ActionException("Only SUPER ADMINs can give Temp Admin Status!")
    }
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val minutes = scanner.nextInt()
      if (minutes <= 0) throw ActionException("The number of minutes must be at least 1.")
      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id)
        throw ActionException(EmuLang.getString("AdminCommandAction.AlreadyAdmin"))
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException(EmuLang.getString("AdminCommandAction.UserAlreadyAdmin"))
      server.accessManager.addTempAdmin(
        user.connectSocketAddress.address.hostAddress,
        minutes.minutes,
      )
      server.announce(
        EmuLang.getString("AdminCommandAction.TempAdminGranted", minutes, user.name),
        false,
        null,
      )
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.TempAdminError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processStealth(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.game != null) throw ActionException("Can't use /stealth while in a gameroom.")
    if (message == "/stealthon") {
      admin.inStealthMode = true
      clientHandler!!.send(InformationMessage(0, "server", "Stealth Mode is on."))
    } else if (message == "/stealthoff") {
      admin.inStealthMode = false
      clientHandler!!.send(InformationMessage(0, "server", "Stealth Mode is off."))
    } else throw ActionException("Stealth Mode Error: /stealthon /stealthoff")
  }

  @Throws(ActionException::class, MessageFormatException::class)
  internal fun processTrivia(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
    triviaFactory: (KailleraServer) -> Trivia = ::Trivia,
    stopTimeoutMs: Long = TRIVIA_STOP_TIMEOUT_MS,
  ) {
    if (message == "/triviareset") {
      val wasRunning = server.switchTrivia
      val oldTrivia = server.trivia
      if (oldTrivia != null) {
        oldTrivia.stop()
        if (!joinTriviaThread(server.triviaThread, stopTimeoutMs)) {
          throw ActionException("Previous trivia is still stopping, try again.")
        }
        if (wasRunning) {
          oldTrivia.saveScores(true)
        }
      }
      server.switchTrivia = false
      server.trivia = null
      server.triviaThread = null
      server.announce("<Trivia> SupraTrivia has been reset!", false, null)
      val trivia = triviaFactory(server)
      val triviaThread = Thread(trivia)
      server.triviaThread = triviaThread
      server.trivia = trivia
      trivia.setTriviaPaused(false)
      triviaThread.start()
    } else if (message == "/triviaon") {
      if (server.switchTrivia) throw ActionException("Trivia already started!")
      server.announce("SupraTrivia has been started!", false, null)
      val trivia = triviaFactory(server)
      val triviaThread = Thread(trivia)
      server.triviaThread = triviaThread
      server.trivia = trivia
      trivia.setTriviaPaused(false)
      triviaThread.start()
    } else if (message == "/triviaoff") {
      val oldTrivia = server.trivia ?: throw ActionException("Trivia needs to be started first!")
      val wasRunning = server.switchTrivia
      oldTrivia.stop()
      if (!joinTriviaThread(server.triviaThread, stopTimeoutMs)) {
        throw ActionException("Previous trivia is still stopping, try again.")
      }
      if (wasRunning) {
        oldTrivia.saveScores(false)
      }
      server.switchTrivia = false
      server.trivia = null
      server.triviaThread = null
      server.announce("SupraTrivia has been stopped!", false, null)
    } else if (message == "/triviapause") {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      server.trivia!!.setTriviaPaused(true)
      server.announce("<Trivia> SupraTrivia will be paused after this question!", false, null)
    } else if (message == "/triviaresume") {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      server.trivia!!.setTriviaPaused(false)
      server.announce("<Trivia> SupraTrivia has been resumed!", false, null)
    } else if (message == "/triviasave") {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      server.trivia!!.saveScores(true)
    } else if (message == "/triviascores") {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      server.trivia!!.displayHighScores(false)
    } else if (message == "/triviawin") {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      server.trivia!!.displayHighScores(true)
    } else if (message.startsWith("/triviaupdate")) {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      val scanner = Scanner(message).useDelimiter(" ")
      try {
        scanner.next()
        val ip = scanner.next()
        val ipUpdate = scanner.next()
        if (server.trivia!!.updateIP(ip, ipUpdate)) {
          server.announce(
            "<Trivia> ${ipUpdate.subSequence(0, 4)}.... Trivia IP was updated!",
            false,
            admin,
          )
        } else {
          server.announce(
            "<Trivia> ${ip.subSequence(0, 4)} was not found!  Error updating score!",
            false,
            admin,
          )
        }
      } catch (e: Exception) {
        throw ActionException("Invalid Trivia Score Update!")
      }
    } else if (message.startsWith("/triviatime")) {
      if (server.trivia == null) {
        throw ActionException("Trivia needs to be started first!")
      }
      val scanner = Scanner(message).useDelimiter(" ")
      try {
        scanner.next()
        val questionTime = scanner.nextInt()
        server.trivia!!.setQuestionTime(questionTime * 1000)
        server.announce(
          "<Trivia> SupraTrivia's question delay has been changed to " + questionTime + "s!",
          false,
          admin,
        )
      } catch (e: Exception) {
        throw ActionException("Invalid Trivia Time!")
      }
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processAnnounce(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val space = message.indexOf(' ')
    if (space < 0) throw ActionException(EmuLang.getString("AdminCommandAction.AnnounceError"))
    var all = false
    if (message.startsWith(COMMAND_ANNOUNCEALL)) {
      all = true
    }
    var announcement = message.substring(space + 1)
    if (announcement.startsWith(":"))
      announcement =
        announcement.substring(
          1
        ) // this protects against people screwing up the emulinker supraclient
    server.announce(announcement, all, null)
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processGameAnnounce(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val gameID = scanner.nextInt()
      val sb = StringBuilder()
      while (scanner.hasNext()) {
        sb.append(scanner.next())
        sb.append(" ")
      }
      val game =
        server.getGame(gameID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.GameNotFound", gameID))
      game.announce(sb.toString())
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.AnnounceGameError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processClear(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    val space = message.indexOf(' ')
    if (space < 0) throw ActionException(EmuLang.getString("AdminCommandAction.ClearError"))
    val targetStr = message.substring(space + 1).trim()

    val inetAddr: InetAddress = resolveTarget(targetStr, server).first

    if (
      admin.accessLevel == AccessManager.ACCESS_SUPERADMIN &&
        server.accessManager.clearTemp(inetAddr!!, true) ||
        admin.accessLevel == AccessManager.ACCESS_ADMIN &&
          server.accessManager.clearTemp(inetAddr, false)
    )
      clientHandler!!.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.ClearSuccess"))
      )
    else
      clientHandler!!.send(
        InformationMessage(0, "server", EmuLang.getString("AdminCommandAction.ClearNotFound"))
      )
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processVersion(
    message: String?,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    try {
      val releaseInfo = server.releaseInfo
      clientHandler!!.send(
        InformationMessage(
          0,
          "server",
          "VERSION: " +
            releaseInfo.productName +
            ": " +
            releaseInfo.version +
            ": " +
            releaseInfo.buildDate.toSimpleUtcDatetime(),
        )
      )
      if (admin.accessLevel >= AccessManager.ACCESS_ADMIN) {
        val props = System.getProperties()
        clientHandler.send(
          InformationMessage(0, "server", "JAVAVER: " + props.getProperty("java.version"))
        )
        clientHandler.send(
          InformationMessage(0, "server", "JAVAVEND: " + props.getProperty("java.vendor"))
        )
        clientHandler.send(
          InformationMessage(0, "server", "OSNAME: " + props.getProperty("os.name"))
        )
        clientHandler.send(
          InformationMessage(0, "server", "OSARCH: " + props.getProperty("os.arch"))
        )
        clientHandler.send(
          InformationMessage(0, "server", "OSVER: " + props.getProperty("os.version"))
        )
        val runtime = Runtime.getRuntime()
        clientHandler.send(
          InformationMessage(0, "server", "NUMPROCS: " + runtime.availableProcessors())
        )
        clientHandler.send(InformationMessage(0, "server", "FREEMEM: " + runtime.freeMemory()))
        clientHandler.send(InformationMessage(0, "server", "MAXMEM: " + runtime.maxMemory()))
        clientHandler.send(InformationMessage(0, "server", "TOTMEM: " + runtime.totalMemory()))
        val env = System.getenv()
        if (EmuUtil.systemIsWindows()) {
          clientHandler.send(InformationMessage(0, "server", "COMPNAME: " + env["COMPUTERNAME"]))
          clientHandler.send(InformationMessage(0, "server", "USER: " + env["USERNAME"]))
        } else {
          clientHandler.send(InformationMessage(0, "server", "COMPNAME: " + env["HOSTNAME"]))
          clientHandler.send(InformationMessage(0, "server", "USER: " + env["USERNAME"]))
        }
      }
    } catch (e: NoSuchElementException) {
      throw ActionException(EmuLang.getString("AdminCommandAction.VersionError"))
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processPermaBan(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (
      admin.accessLevel != AccessManager.ACCESS_SUPERADMIN &&
        admin.accessLevel != AccessManager.ACCESS_ADMIN
    ) {
      throw ActionException("You don't have access to permaban.")
    }
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val reasonStr =
        if (scanner.hasNext()) {
          val sb = java.lang.StringBuilder()
          while (scanner.hasNext()) {
            sb.append(scanner.next()).append(" ")
          }
          sb.toString().trim()
        } else null

      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id) throw ActionException("Can not permaban yourself.")
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException("Can not permaban an admin.")

      try {
        server.accessManager.addPermaBan(
          user.connectSocketAddress.address.hostAddress,
          admin.name,
          reasonStr,
        )
      } catch (e: AccessException) {
        // Do not tell everyone the user is banned (or kick them) if the ban was not saved.
        throw ActionException("Permaban failed: ${e.message}")
      }
      server.announce("Admin ${admin.name} permanently banned ${user.name}!", false, null)
      user.quit("You have been permanently banned.")
    } catch (e: NoSuchElementException) {
      throw ActionException("Permaban Error: /permaban <UserID> <Optional Reason>")
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processPermaMute(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (
      admin.accessLevel != AccessManager.ACCESS_SUPERADMIN &&
        admin.accessLevel != AccessManager.ACCESS_ADMIN
    ) {
      throw ActionException("You don't have access to permamute.")
    }
    val scanner = Scanner(message).useDelimiter(" ")
    try {
      scanner.next()
      val userID = scanner.nextInt()
      val reasonStr =
        if (scanner.hasNext()) {
          val sb = java.lang.StringBuilder()
          while (scanner.hasNext()) {
            sb.append(scanner.next()).append(" ")
          }
          sb.toString().trim()
        } else null

      val user =
        server.getUser(userID)
          ?: throw ActionException(EmuLang.getString("AdminCommandAction.UserNotFound", userID))
      if (user.id == admin.id) throw ActionException("Can not permamute yourself.")
      val access = server.accessManager.getAccess(user.connectSocketAddress.address)
      if (
        access >= AccessManager.ACCESS_ADMIN && admin.accessLevel != AccessManager.ACCESS_SUPERADMIN
      )
        throw ActionException("Can not permamute an admin.")

      try {
        server.accessManager.addPermaMute(
          user.connectSocketAddress.address.hostAddress,
          admin.name,
          reasonStr,
        )
      } catch (e: AccessException) {
        throw ActionException("Permamute failed: ${e.message}")
      }
      server.announce("Admin ${admin.name} permanently muted ${user.name}!", false, null)
    } catch (e: NoSuchElementException) {
      throw ActionException("Permamute Error: /permamute <UserID> <Optional Reason>")
    }
  }

  @Throws(ActionException::class, MessageFormatException::class)
  private fun processInfo(
    message: String,
    server: KailleraServer,
    admin: KailleraUser,
    clientHandler: V086ClientHandler?,
  ) {
    if (admin.accessLevel < AccessManager.ACCESS_ADMIN) return
    val space = message.indexOf(' ')
    if (space < 0) throw ActionException("Usage: /info <IP, UserID, or Name>")
    val targetStr = message.substring(space + 1).trim()

    val (inetAddr, matchedUserName) = resolveTarget(targetStr, server)
    val userName = matchedUserName ?: targetStr

    val tempBan = server.accessManager.getTempBan(inetAddr)
    val silence = server.accessManager.getSilence(inetAddr)
    val access = server.accessManager.getAccess(inetAddr)

    clientHandler!!.send(
      InformationMessage(0, "server", "Info for $userName (${inetAddr.hostAddress}):")
    )
    clientHandler.send(
      InformationMessage(
        0,
        "server",
        "Access Level: ${AccessManager.ACCESS_NAMES.getOrNull(access) ?: access}",
      )
    )

    if (tempBan != null) {
      clientHandler.send(
        InformationMessage(
          0,
          "server",
          "Active Temp Ban: Issuer: ${tempBan.issuer}, Reason: ${tempBan.reason ?: "None"}",
        )
      )
    }
    if (silence != null) {
      clientHandler.send(
        InformationMessage(
          0,
          "server",
          "Active Silence: Issuer: ${silence.issuer}, Reason: ${silence.reason ?: "None"}",
        )
      )
    }
    if (tempBan == null && silence == null) {
      clientHandler.send(InformationMessage(0, "server", "No active temporary restrictions."))
    }
  }

  private fun joinTriviaThread(
    thread: Thread?,
    timeoutMs: Long = TRIVIA_STOP_TIMEOUT_MS,
  ): Boolean {
    if (thread == null) return true
    if (thread !== Thread.currentThread()) {
      try {
        thread.join(timeoutMs)
      } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
      }
    }
    if (thread.isAlive) {
      logger.atWarning().log("Previous trivia thread did not exit within %d ms", timeoutMs)
      return false
    }
    return true
  }

  companion object {
    /**
     * Resolves the argument of `/clear` and `/info` to an address (and the matching user's name, if
     * it identified a user).
     *
     * Resolution order is user ID, IP literal, user name, then host name. A purely numeric target
     * checks user ID first and then user name, and is never handed to [InetAddress.getByName]
     * (which accepts `"5"` as `0.0.0.5`). IP literals are parsed purely in memory via [NetUtil] so
     * nicknames containing `:` cannot trigger a blocking DNS lookup on the network thread, and the
     * DNS fallback only runs for plausible multi-label RFC 1123 host names (at least two
     * dot-separated labels) so single-label offline nicknames never stall packet handling.
     */
    internal fun resolveTarget(
      target: String,
      server: KailleraServer,
      hostResolver: (String) -> InetAddress = InetAddress::getByName,
    ): Pair<InetAddress, String?> {
      val targetId = target.toIntOrNull()
      if (targetId != null) {
        val user = server.getUser(targetId)
        if (user != null) return user.connectSocketAddress.address to user.name
      }

      NetUtil.createInetAddressFromIpAddressString(target)?.let {
        return it to null
      }

      val user = server.usersMap.values.firstOrNull { it.name.equals(target, ignoreCase = true) }
      if (user != null) return user.connectSocketAddress.address to user.name

      // Last resort, kept for admins who pass a multi-label host name. Requiring at least two
      // RFC 1123 labels ensures single-label offline nicknames (like "bob" or "Mario-64"),
      // numeric/dotted-numeric inputs (which InetAddress.getByName parses as IPv4 shorthand), and
      // nicknames with non-hostname characters never trigger blocking DNS lookups on the network
      // thread.
      if (targetId == null && isPlausibleHostname(target)) {
        try {
          return hostResolver(target) to null
        } catch (e: Exception) {
          // Fall through.
        }
      }
      throw ActionException("Could not find user with ID, IP or Name: $target")
    }

    private fun isPlausibleHostname(target: String): Boolean {
      val normalized = if (target.endsWith('.')) target.dropLast(1) else target
      if (normalized.isEmpty() || normalized.length > 253) return false
      if (normalized.all { it in '0'..'9' || it == '.' }) return false
      val labels = normalized.split('.')
      if (labels.size < 2) return false
      return labels.all { label ->
        label.length in 1..63 &&
          label.first().isAsciiAlphanumeric() &&
          label.last().isAsciiAlphanumeric() &&
          label.all { it.isAsciiAlphanumeric() || it == '-' }
      }
    }

    private fun Char.isAsciiAlphanumeric(): Boolean =
      this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'

    private val logger = FluentLogger.forEnclosingClass()

    private const val TRIVIA_STOP_TIMEOUT_MS = 1_000L

    private const val COMMAND_ANNOUNCE = "/announce"

    private const val COMMAND_ANNOUNCEALL = "/announceall"

    private const val COMMAND_ANNOUNCEGAME = "/announcegame"

    private const val COMMAND_BAN = "/ban"

    private const val COMMAND_CLEAR = "/clear"

    private const val COMMAND_CLOSEGAME = "/closegame"

    private const val COMMAND_FINDGAME = "/findgame"

    private const val COMMAND_FINDUSER = "/finduser"

    private const val COMMAND_HELP = "/help"

    private const val COMMAND_KICK = "/kick"

    private const val COMMAND_SILENCE = "/silence"

    private const val COMMAND_TEMPADMIN = "/tempadmin"

    private const val COMMAND_TRIVIA = "/trivia"

    private const val COMMAND_VERSION = "/version"

    // SF MOD
    private const val COMMAND_STEALTH = "/stealth"

    private const val COMMAND_TEMPELEVATED = "/tempelevated"

    private const val COMMAND_TEMPMODERATOR = "/tempmoderator"

    private const val COMMAND_PERMABAN = "/permaban"

    private const val COMMAND_PERMAMUTE = "/permamute"

    private const val COMMAND_INFO = "/info"
  }
}
