package com.ice.streamerspeech

import android.content.Context
import com.google.gson.Gson
import com.google.gson.GsonBuilder

class ConfigManager(context: Context) {
    private val prefs = context.getSharedPreferences("streamerspeech_cfg", Context.MODE_PRIVATE)
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()

    init {
        NameSplitter.init(context.applicationContext)
    }

    fun load(): AppConfig {
        val raw = prefs.getString("config_json", null) ?: return AppConfig()
        return try {
            gson.fromJson(raw, AppConfig::class.java) ?: AppConfig()
        } catch (_: Exception) {
            AppConfig()
        }
    }

    fun save(config: AppConfig) {
        prefs.edit().putString("config_json", gson.toJson(config)).apply()
    }

    fun toJson(config: AppConfig): String = gson.toJson(config)

    fun fromJson(json: String): AppConfig? = try {
        gson.fromJson(json, AppConfig::class.java)
    } catch (_: Exception) {
        null
    }

    fun shouldAllowRole(msg: ChatMessage, cfg: AppConfig): Boolean {
        if (msg.isSuperChat) return cfg.allowSuperChat
        if (msg.isOwner) return cfg.allowOwner
        if (msg.isMod) return cfg.allowMod
        if (msg.isMember) return cfg.allowMember
        return cfg.allowViewer
    }

    fun isUserMuted(author: String, cfg: AppConfig): Boolean {
        return cfg.mutedUsers.any { it.equals(author.trim(), ignoreCase = true) }
    }

    fun cleanUsernameForSpeech(author: String, cfg: AppConfig = load()): String {
        return NameSplitter.cleanForSpeech(author, cfg.customNames)
    }

    fun formatForSpeech(msg: ChatMessage, cfg: AppConfig): String? {
        if (isUserMuted(msg.author, cfg)) return null
        val focus = cfg.focusUser
        if (!focus.isNullOrBlank() && !msg.author.equals(focus, ignoreCase = true)) return null
        if (!shouldAllowRole(msg, cfg)) return null

        var body = msg.text.trim()
        if (body.isEmpty()) return null
        // Clean @mention prefix inside messages so TTS skips saying "at the rate"
        body = body.replace(Regex("@([A-Za-z0-9_.-]+)"), "$1")

        if (cfg.skipLinksAndCommands) {
            if (body.startsWith("!")) return null
            body = body.replace(Regex("https?://\\S+"), "")
            body = body.replace(Regex("[^\\p{L}\\p{N}\\p{P}\\p{Z}]"), "")
            body = body.trim()
            if (body.isEmpty()) return null
        }

        val lower = body.lowercase()
        if (cfg.mutedKeywords.any { it.isNotBlank() && lower.contains(it.lowercase()) }) {
            return null
        }

        if (body.length > cfg.maxChars) {
            body = body.take(cfg.maxChars)
        }

        return if (cfg.readUsername) {
            val cleanUser = cleanUsernameForSpeech(msg.author, cfg)
            "$cleanUser said, $body"
        } else {
            body
        }
    }
}
