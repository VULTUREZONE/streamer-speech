package com.ice.streamerspeech

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.app.NotificationCompat
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs

class TtsService : Service(), TextToSpeech.OnInitListener {

    companion object {
        const val ACTION_TOGGLE_AUTO = "com.ice.streamerspeech.TOGGLE_AUTO"
        const val ACTION_SKIP = "com.ice.streamerspeech.SKIP"
        const val ACTION_CLEAR = "com.ice.streamerspeech.CLEAR"
        private const val CHANNEL_ID = "streamerspeech_tts_channel"
        private const val NOTIF_ID = 1001
    }

    interface Listener {
        fun onStateChanged(
            nowSpeaking: ChatMessage?,
            queueSize: Int,
            autoRead: Boolean,
            mutedAll: Boolean
        )
    }

    inner class LocalBinder : Binder() {
        fun getService(): TtsService = this@TtsService
    }

    private val binder = LocalBinder()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private lateinit var configManager: ConfigManager
    var config: AppConfig = AppConfig()
        private set

    private val queue = ArrayDeque<ChatMessage>()
    private var currentMsg: ChatMessage? = null
    var autoRead: Boolean = true
        private set
    var mutedAll: Boolean = false
        private set
    var listener: Listener? = null

    override fun onCreate() {
        super.onCreate()
        configManager = ConfigManager(this)
        config = configManager.load()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Ready"))
        tts = TextToSpeech(this, this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_AUTO -> toggleAutoRead()
            ACTION_SKIP -> skipCurrent()
            ACTION_CLEAR -> clearQueue()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale("hi", "IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) { onSpeechFinished() }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { onSpeechFinished() }
            })
            applyVoice(config.voiceName)
            speakNextIfNeeded()
        }
    }

    fun getAvailableVoices(): List<Voice> {
        if (!ttsReady) return emptyList()
        return tts?.voices
            ?.filter { it.locale.language in listOf("hi", "en", "bn", "mr", "ta", "te") }
            ?.sortedBy { "${it.locale.displayLanguage} - ${it.name}" }
            ?: emptyList()
    }

    fun updateConfig(newConfig: AppConfig) {
        config = newConfig
        configManager.save(newConfig)
        applyVoice(newConfig.voiceName)
        notifyUI()
    }

    private fun applyVoice(voiceName: String) {
        if (!ttsReady || voiceName.isBlank()) return
        tts?.voices?.firstOrNull { it.name == voiceName }?.let { tts?.voice = it }
    }

    fun enqueue(msg: ChatMessage) {
        if (mutedAll || !config.phoneVoiceOn) return
        val speakText = configManager.formatForSpeech(msg, config) ?: return
        if (speakText.isBlank()) return

        synchronized(queue) {
            if (config.priorityQueue && msg.isPriority) {
                queue.addFirst(msg)
            } else {
                queue.addLast(msg)
            }
            if (queue.size > 150) {
                queue.removeLast()
            }
        }
        notifyUI()
        if (autoRead) speakNextIfNeeded()
    }

    fun setPhoneVoiceEnabled(enabled: Boolean) {
        config.phoneVoiceOn = enabled
        configManager.save(config)
        if (!enabled) {
            tts?.stop()
            currentMsg = null
        } else if (autoRead && !mutedAll) {
            speakNextIfNeeded()
        }
        notifyUI()
    }

    fun speakNow(msg: ChatMessage) {
        val body = if (config.readUsername) {
            val cleanUser = configManager.cleanUsernameForSpeech(msg.author, config)
            "$cleanUser: ${msg.text}"
        } else {
            msg.text
        }
        tts?.stop()
        currentMsg = msg
        speakText(body, msg)
        notifyUI()
    }

    fun skipCurrent() {
        tts?.stop()
        currentMsg = null
        notifyUI()
        if (autoRead && !mutedAll) speakNextIfNeeded()
    }

    fun skipUser(username: String) {
        synchronized(queue) {
            queue.removeAll { it.author.equals(username, ignoreCase = true) }
        }
        if (currentMsg?.author.equals(username, ignoreCase = true)) {
            skipCurrent()
        } else {
            notifyUI()
        }
    }

    fun skipCurrentUser() {
        val target = currentMsg?.author ?: return
        skipUser(target)
    }

    fun clearQueue() {
        synchronized(queue) { queue.clear() }
        tts?.stop()
        currentMsg = null
        notifyUI()
    }

    fun toggleAutoRead() {
        autoRead = !autoRead
        if (!autoRead) {
            tts?.stop()
            currentMsg = null
        } else {
            speakNextIfNeeded()
        }
        notifyUI()
    }

    fun toggleMuteAll() {
        mutedAll = !mutedAll
        if (mutedAll) {
            tts?.stop()
            currentMsg = null
        } else if (autoRead) {
            speakNextIfNeeded()
        }
        notifyUI()
    }

    private fun onSpeechFinished() {
        currentMsg = null
        notifyUI()
        if (autoRead && !mutedAll) speakNextIfNeeded()
    }

    private fun speakNextIfNeeded() {
        if (!ttsReady || currentMsg != null || mutedAll || !autoRead) return
        val next = synchronized(queue) { if (queue.isNotEmpty()) queue.removeFirst() else null } ?: return
        val text = configManager.formatForSpeech(next, config)
        if (text.isNullOrBlank()) {
            speakNextIfNeeded()
            return
        }
        currentMsg = next
        speakText(text, next)
        notifyUI()
    }

    private fun speakText(text: String, msg: ChatMessage) {
        if (!ttsReady) return
        tts?.setSpeechRate(config.speechRate.coerceIn(0.6f, 2.2f))
        val pitchOffset = if (config.personalityVoice) {
            ((abs(msg.author.hashCode()) % 5) - 2) * 0.08f
        } else 0f
        tts?.setPitch((config.pitch + pitchOffset).coerceIn(0.65f, 1.6f))
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, msg.id)
    }

    private fun notifyUI() {
        val qSize = synchronized(queue) { queue.size }
        val cur = currentMsg
        val statusText = when {
            mutedAll -> "Muted"
            cur != null -> "${cur.author}: ${cur.text}"
            !autoRead -> "Paused • Q:$qSize"
            else -> "Listening • Q:$qSize"
        }
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(statusText))
        listener?.onStateChanged(currentMsg, qSize, autoRead, mutedAll)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "StreamerSpeech TTS", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pauseIntent = PendingIntent.getService(this, 1, Intent(this, TtsService::class.java).setAction(ACTION_TOGGLE_AUTO), PendingIntent.FLAG_IMMUTABLE)
        val skipIntent = PendingIntent.getService(this, 2, Intent(this, TtsService::class.java).setAction(ACTION_SKIP), PendingIntent.FLAG_IMMUTABLE)
        val clearIntent = PendingIntent.getService(this, 3, Intent(this, TtsService::class.java).setAction(ACTION_CLEAR), PendingIntent.FLAG_IMMUTABLE)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle("StreamerSpeech")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(if (autoRead) R.drawable.ic_pause else R.drawable.ic_play, if (autoRead) "Pause" else "Play", pauseIntent)
            .addAction(R.drawable.ic_skip_next, "Skip", skipIntent)
            .addAction(R.drawable.ic_clear_queue, "Clear", clearIntent)
            .build()
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
