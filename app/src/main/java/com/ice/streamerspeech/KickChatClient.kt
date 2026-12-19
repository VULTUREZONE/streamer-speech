package com.ice.streamerspeech

import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

class KickChatClient(
    private val onMessage: (ChatMessage) -> Unit
) {
    private val client = OkHttpClient()
    private var webSocket: WebSocket? = null
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    fun connect(chatroomIdRaw: String) {
        disconnect()
        val chatroomId = chatroomIdRaw.trim()
        if (chatroomId.isEmpty() || !chatroomId.all { it.isDigit() }) return

        val url = "wss://ws-us2.pusher.com/app/32cbd69e4b950bf97679?protocol=7&client=js&version=8.4.0&flash=false"
        val req = Request.Builder().url(url).build()

        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val sub = "{\"event\":\"pusher:subscribe\",\"data\":{\"auth\":\"\",\"channel\":\"chatrooms.$chatroomId.v2\"}}"
                ws.send(sub)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                try {
                    val root = JsonParser.parseString(text).asJsonObject
                    val ev = root.get("event")?.asString ?: return
                    if (!ev.contains("ChatMessageEvent")) return

                    val dataStr = root.get("data")?.asString ?: return
                    val data = JsonParser.parseString(dataStr).asJsonObject
                    val content = data.get("content")?.asString?.trim() ?: return
                    val sender = data.getAsJsonObject("sender") ?: return
                    val author = sender.get("username")?.asString ?: "KickUser"

                    var isOwner = false
                    var isMod = false
                    var isMember = false
                    val badges = sender.getAsJsonObject("identity")?.getAsJsonArray("badges")
                    badges?.forEach { b ->
                        when (b.asJsonObject.get("type")?.asString?.lowercase() ?: "") {
                            "broadcaster" -> isOwner = true
                            "moderator" -> isMod = true
                            "subscriber", "og", "founder" -> isMember = true
                        }
                    }

                    onMessage(
                        ChatMessage(
                            id = "kk_${System.currentTimeMillis()}_${Random.nextInt(1000)}",
                            platform = Platform.KICK,
                            author = author,
                            text = content,
                            timestamp = timeFmt.format(Date()),
                            isOwner = isOwner,
                            isMod = isMod,
                            isMember = isMember
                        )
                    )
                } catch (_: Exception) {
                }
            }
        })
    }

    fun disconnect() {
        webSocket?.close(1000, "bye")
        webSocket = null
    }
}
