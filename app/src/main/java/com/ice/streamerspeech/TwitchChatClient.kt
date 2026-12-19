package com.ice.streamerspeech

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class TwitchChatClient(
    private val onMessage: (ChatMessage) -> Unit
) {
    private val client = OkHttpClient()
    private var webSocket: WebSocket? = null
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun connect(channelRaw: String) {
        disconnect()
        val channel = channelRaw.trim().lowercase().removePrefix("#")
        if (channel.isEmpty()) return

        val req = Request.Builder().url("wss://irc-ws.chat.twitch.tv:443").build()
        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val nick = "justinfan${Random.nextInt(10000, 99999)}"
                ws.send("CAP REQ :twitch.tv/tags")
                ws.send("PASS SCHMOOPIIE")
                ws.send("NICK $nick")
                ws.send("JOIN #$channel")
            }

            override fun onMessage(ws: WebSocket, text: String) {
                text.split("\r\n").forEach { line ->
                    if (line.startsWith("PING")) {
                        ws.send("PONG :tmi.twitch.tv")
                    } else if (line.contains("PRIVMSG")) {
                        parsePrivMsg(line)?.let(onMessage)
                    }
                }
            }
        })
    }

    private fun parsePrivMsg(line: String): ChatMessage? {
        var badges = ""
        var displayName = ""
        var rest = line

        if (rest.startsWith("@")) {
            val spaceIdx = rest.indexOf(' ')
            if (spaceIdx > 0) {
                rest.substring(1, spaceIdx).split(";").forEach { kv ->
                    val parts = kv.split("=", limit = 2)
                    if (parts.size == 2) {
                        when (parts[0]) {
                            "badges" -> badges = parts[1]
                            "display-name" -> displayName = parts[1]
                        }
                    }
                }
                rest = rest.substring(spaceIdx + 1)
            }
        }

        val privIdx = rest.indexOf("PRIVMSG")
        if (privIdx < 0) return null
        val msgStart = rest.indexOf(" :", privIdx)
        if (msgStart < 0) return null

        val message = rest.substring(msgStart + 2).trim()
        val fallbackName = rest.substringAfter(":").substringBefore("!")
        val author = displayName.ifBlank { fallbackName }

        return ChatMessage(
            id = "tw_${System.currentTimeMillis()}_${Random.nextInt(1000)}",
            platform = Platform.TWITCH,
            author = author,
            text = message,
            timestamp = timeFmt.format(Date()),
            isOwner = badges.contains("broadcaster"),
            isMod = badges.contains("moderator"),
            isMember = badges.contains("subscriber")
        )
    }

    fun disconnect() {
        webSocket?.close(1000, "bye")
        webSocket = null
    }
}
