package com.ice.streamerspeech

enum class Platform(val badge: String) {
    YOUTUBE("YT"),
    TWITCH("TW"),
    KICK("KK")
}

data class ChatMessage(
    val id: String,
    val platform: Platform,
    val author: String,
    val text: String,
    val timestamp: String,
    val isOwner: Boolean = false,
    val isMod: Boolean = false,
    val isMember: Boolean = false,
    val isSuperChat: Boolean = false,
    val superAmount: String = "",
    val avatarUrl: String = ""
) {
    val isPriority: Boolean
        get() = isOwner || isMod || isSuperChat

    fun primaryRoleLabel(): String? = when {
        isSuperChat -> if (superAmount.isNotBlank()) "SC $superAmount" else "SUPER"
        isOwner -> "OWNER"
        isMod -> "MOD"
        isMember -> "MEM"
        else -> null
    }
}

data class ChatterInfo(
    val author: String,
    val platform: Platform,
    var count: Int,
    var latestMessage: ChatMessage
)

data class AppConfig(
    var youtubeId: String = "",
    var autoFallbackOAuth: Boolean = true,
    var useYouTubeOAuth: Boolean = false,
    var twitchChannel: String = "",
    var kickChatroomId: String = "",
    var voiceName: String = "",
    var speechRate: Float = 1.0f,
    var pitch: Float = 1.0f,
    var readUsername: Boolean = true,
    var personalityVoice: Boolean = false,
    var skipLinksAndCommands: Boolean = true,
    var priorityQueue: Boolean = true,
    var maxChars: Int = 140,
    var allowOwner: Boolean = true,
    var allowMod: Boolean = true,
    var allowMember: Boolean = true,
    var allowSuperChat: Boolean = true,
    var allowViewer: Boolean = true,
    var phoneVoiceOn: Boolean = true,
    var obsServerOn: Boolean = true,
    var obsChatOn: Boolean = true,
    var obsVoiceOn: Boolean = false,
    var focusUser: String? = null,
    var mutedUsers: MutableSet<String> = mutableSetOf("nightbot", "streamelements"),
    var mutedKeywords: MutableSet<String> = mutableSetOf(),
    var customNames: MutableMap<String, String> = mutableMapOf()
)
