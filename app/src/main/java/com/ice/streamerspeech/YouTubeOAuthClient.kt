package com.ice.streamerspeech

import android.accounts.Account
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class YouTubeOAuthClient(
    private val context: Context,
    private val onMessage: (ChatMessage) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val http = OkHttpClient()
    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val seenIds = LinkedHashSet<String>()

    private var liveChatId: String? = null
    private var nextPageToken: String? = null
    private var activeAccount: Account? = null

    fun start(account: Account, videoIdOrEmpty: String) {
        stop()
        activeAccount = account
        running.set(true)
        seenIds.clear()
        nextPageToken = null
        liveChatId = null

        executor.execute {
            try {
                val token = fetchToken(account)
                if (token.isNullOrBlank()) {
                    postStatus("Google token failed. Sign in again.")
                    running.set(false)
                    return@execute
                }
                val chatId = if (videoIdOrEmpty.isNotBlank() && !videoIdOrEmpty.startsWith("@")) {
                    fetchChatIdForVideo(token, videoIdOrEmpty)
                } else {
                    fetchMyActiveChatId(token)
                }
                if (chatId.isNullOrBlank()) {
                    postStatus("No active private/members live chat found.")
                    running.set(false)
                    return@execute
                }
                liveChatId = chatId
                postStatus("YouTube OAuth connected (Private/Members)")
                pollLoop(token)
            } catch (e: Exception) {
                postStatus("OAuth error: ${e.message}")
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        handler.removeCallbacksAndMessages(null)
    }

    private fun fetchToken(account: Account): String? = try {
        GoogleAuthUtil.getToken(context, account, "oauth2:https://www.googleapis.com/auth/youtube.readonly")
    } catch (e: Exception) {
        postStatus("Auth token error: ${e.message}")
        null
    }

    private fun fetchMyActiveChatId(token: String): String? {
        val url = "https://www.googleapis.com/youtube/v3/liveBroadcasts?part=snippet,status&broadcastStatus=active&mine=true"
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: return null
            if (!resp.isSuccessful) {
                postStatus("Broadcast API error ${resp.code}")
                return null
            }
            val items = JsonParser.parseString(body).asJsonObject.getAsJsonArray("items") ?: return null
            if (items.size() == 0) return null
            return items[0].asJsonObject.getAsJsonObject("snippet")?.get("liveChatId")?.asString
        }
    }

    private fun fetchChatIdForVideo(token: String, videoId: String): String? {
        val url = "https://www.googleapis.com/youtube/v3/videos?part=liveStreamingDetails&id=$videoId"
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer $token").build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: return null
            if (!resp.isSuccessful) {
                postStatus("Videos API error ${resp.code}")
                return null
            }
            val items = JsonParser.parseString(body).asJsonObject.getAsJsonArray("items") ?: return null
            if (items.size() == 0) return null
            return items[0].asJsonObject.getAsJsonObject("liveStreamingDetails")?.get("activeLiveChatId")?.asString
        }
    }

    private fun pollLoop(initialToken: String) {
        if (!running.get()) return
        val chatId = liveChatId ?: return
        var token = initialToken

        try {
            val sb = StringBuilder("https://www.googleapis.com/youtube/v3/liveChat/messages")
                .append("?part=snippet,authorDetails&liveChatId=").append(chatId)
            if (!nextPageToken.isNullOrBlank()) sb.append("&pageToken=").append(nextPageToken)

            val req = Request.Builder().url(sb.toString()).addHeader("Authorization", "Bearer $token").build()
            var delayMs = 5000L

            http.newCall(req).execute().use { resp ->
                if (resp.code == 401 && activeAccount != null) {
                    GoogleAuthUtil.clearToken(context, token)
                    val acct = activeAccount
                    if (acct != null) token = fetchToken(acct) ?: token
                    scheduleNext(token, 3000L)
                    return
                }
                val body = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    postStatus("LiveChat API error ${resp.code}")
                    scheduleNext(token, 10000L)
                    return
                }

                val root = JsonParser.parseString(body).asJsonObject
                nextPageToken = root.get("nextPageToken")?.asString
                delayMs = (root.get("pollingIntervalMillis")?.asLong ?: 5000L).coerceAtLeast(4000L)

                root.getAsJsonArray("items")?.forEach { elem ->
                    val obj = elem.asJsonObject
                    val id = obj.get("id")?.asString ?: return@forEach
                    if (!seenIds.add(id)) return@forEach
                    if (seenIds.size > 1500) {
                        val it = seenIds.iterator()
                        if (it.hasNext()) { it.next(); it.remove() }
                    }

                    val snippet = obj.getAsJsonObject("snippet") ?: return@forEach
                    val author = obj.getAsJsonObject("authorDetails") ?: return@forEach
                    val displayName = author.get("displayName")?.asString ?: "Viewer"
                    val displayMsg = snippet.get("displayMessage")?.asString ?: return@forEach
                    val type = snippet.get("type")?.asString ?: ""

                    val msg = ChatMessage(
                        id = "yto_$id",
                        platform = Platform.YOUTUBE,
                        author = displayName,
                        text = displayMsg,
                        timestamp = timeFmt.format(Date()),
                        isOwner = author.get("isChatOwner")?.asBoolean ?: false,
                        isMod = author.get("isChatModerator")?.asBoolean ?: false,
                        isMember = author.get("isChatSponsor")?.asBoolean ?: false,
                        isSuperChat = type == "superChatEvent" || type == "superStickerEvent",
                        superAmount = snippet.getAsJsonObject("superChatDetails")?.get("amountDisplayString")?.asString ?: ""
                    )
                    handler.post { onMessage(msg) }
                }
            }
            scheduleNext(token, delayMs)
        } catch (e: Exception) {
            postStatus("Polling retry: ${e.message}")
            scheduleNext(token, 8000L)
        }
    }

    private fun scheduleNext(token: String, delayMs: Long) {
        if (!running.get()) return
        handler.postDelayed({ if (running.get()) executor.execute { pollLoop(token) } }, delayMs)
    }

    private fun postStatus(msg: String) {
        handler.post { onStatus(msg) }
    }
}
