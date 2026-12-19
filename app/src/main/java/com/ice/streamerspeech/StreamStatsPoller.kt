package com.ice.streamerspeech

import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class StreamStatsPoller(
    private val onStats: (isLiveExplicit: Boolean?, viewerCount: Int?) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var task: ScheduledFuture<*>? = null
    @Volatile private var activeVideoId: String = ""

    fun start(videoId: String) {
        val clean = videoId.trim()
        if (clean.length != 11) return
        stop()
        activeVideoId = clean
        task = scheduler.scheduleAtFixedRate({
            try {
                fetch(clean)
            } catch (_: Exception) {
            }
        }, 0, 60, TimeUnit.SECONDS)
    }

    fun stop() {
        activeVideoId = ""
        task?.cancel(true)
        task = null
    }

    fun shutdown() {
        stop()
        scheduler.shutdownNow()
    }

    private fun fetch(videoId: String) {
        val req = Request.Builder()
            .url("https://www.youtube.com/watch?v=$videoId")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+999")
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful || activeVideoId != videoId) return
                    val html = res.body?.string() ?: return
                    val isLiveExplicit: Boolean? = when {
                        html.contains("\"isLiveNow\":true") -> true
                        html.contains("\"isLiveNow\":false") -> false
                        html.contains("\"isLive\":true") -> true
                        else -> null
                    }
                    val viewers = parseViewerCount(html)
                    if (activeVideoId == videoId) {
                        onStats(isLiveExplicit, viewers)
                    }
                }
            }
        })
    }

    private fun parseViewerCount(html: String): Int? {
        Regex("\"concurrentViewers\":\"(\\d+)\"")
            .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }

        Regex("\"originalViewCount\":\"(\\d+)\"")
            .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }

        Regex("\"text\":\"([0-9][0-9,]*)\"\\s*\\},\\s*\\{\\s*\"text\":\"\\s*watching", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.replace(",", "")?.toIntOrNull()?.let { return it }

        Regex("\\b([0-9][0-9,]*) watching now", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.getOrNull(1)?.replace(",", "")?.toIntOrNull()?.let { return it }

        return null
    }
}
