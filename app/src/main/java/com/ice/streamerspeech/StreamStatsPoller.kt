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
    private val onStats: (isLive: Boolean, viewerCount: Int?) -> Unit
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
        task = scheduler.scheduleAtFixedRate({ fetch(clean) }, 2, 35, TimeUnit.SECONDS)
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
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful || activeVideoId != videoId) return
                    val html = res.body?.string() ?: return
                    val isLiveNow = html.contains("\"isLiveNow\":true") ||
                        (html.contains("\"isLive\":true") && !html.contains("\"isLiveNow\":false"))
                    val viewers = Regex("\"concurrentViewers\":\"(\\d+)\"")
                        .find(html)?.groupValues?.getOrNull(1)?.toIntOrNull()
                    if (activeVideoId == videoId) {
                        onStats(isLiveNow, viewers)
                    }
                }
            }
        })
    }
}
