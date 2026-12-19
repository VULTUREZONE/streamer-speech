package com.ice.streamerspeech

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.ice.streamerspeech.databinding.ItemChatMessageBinding
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class ChatAdapter(
    private val onPlayClick: (ChatMessage) -> Unit,
    private val onSkipUserClick: (ChatMessage) -> Unit,
    private val onMuteClick: (ChatMessage) -> Unit,
    private val onUserTap: (ChatMessage) -> Unit,
    private val isMuted: (String) -> Boolean,
    private val isFocused: (String) -> Boolean
) : RecyclerView.Adapter<ChatAdapter.VH>() {

    private val items = mutableListOf<ChatMessage>()
    private val avatarClient = OkHttpClient()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val avatarCache = LruCache<String, Bitmap>(80)
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    var activeMessageId: String? = null
        set(value) {
            if (field == value) return
            val oldId = field
            field = value
            if (oldId != null) {
                val oldIdx = items.indexOfFirst { it.id == oldId }
                if (oldIdx >= 0) notifyItemChanged(oldIdx)
            }
            if (value != null) {
                val newIdx = items.indexOfFirst { it.id == value }
                if (newIdx >= 0) notifyItemChanged(newIdx)
            }
        }

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        if (items.size > 500) {
            items.removeAt(0)
            notifyItemRemoved(0)
        }
        notifyItemInserted(items.size - 1)
    }

    fun refreshStates() {
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemChatMessageBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val msg = items[position]
        val b = holder.binding
        val ctx = b.root.context

        // Avatar (real YouTube DP when available, colored initial fallback otherwise)
        val initial = msg.author.trim().removePrefix("@").firstOrNull()?.uppercaseChar()?.toString() ?: "?"
        b.tvAvatarFallback.text = initial
        val url = msg.avatarUrl.trim()
        b.ivAvatar.tag = url

        val cached = if (url.isNotEmpty()) avatarCache.get(url) else null
        if (cached != null) {
            b.ivAvatar.setImageBitmap(cached)
            b.ivAvatar.visibility = View.VISIBLE
            b.tvAvatarFallback.visibility = View.GONE
        } else {
            b.ivAvatar.setImageDrawable(null)
            b.ivAvatar.visibility = View.GONE
            b.tvAvatarFallback.visibility = View.VISIBLE
            if (url.startsWith("http") && inFlight.add(url)) {
                val req = Request.Builder().url(url).build()
                avatarClient.newCall(req).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        inFlight.remove(url)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        inFlight.remove(url)
                        response.use { res ->
                            if (!res.isSuccessful) return
                            val bytes = res.body?.bytes() ?: return
                            val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
                            val circle = toCircleBitmap(raw)
                            if (circle != raw) raw.recycle()
                            avatarCache.put(url, circle)
                            mainHandler.post {
                                if (b.ivAvatar.tag == url) {
                                    b.ivAvatar.setImageBitmap(circle)
                                    b.ivAvatar.visibility = View.VISIBLE
                                    b.tvAvatarFallback.visibility = View.GONE
                                }
                            }
                        }
                    }
                })
            }
        }

        b.tvPlatform.text = msg.platform.badge
        val platColor = when (msg.platform) {
            Platform.YOUTUBE -> R.color.accent_yt
            Platform.TWITCH -> R.color.accent_twitch
            Platform.KICK -> R.color.accent_kick
        }
        b.tvPlatform.background.setTint(ContextCompat.getColor(ctx, platColor))
        b.tvPlatform.setTextColor(if (msg.platform == Platform.KICK) Color.BLACK else Color.WHITE)

        val role = msg.primaryRoleLabel()
        if (role != null) {
            b.tvRole.visibility = View.VISIBLE
            b.tvRole.text = role
            val roleColor = when {
                msg.isSuperChat -> R.color.accent_gold
                msg.isOwner -> R.color.accent_red
                msg.isMod -> R.color.accent_mod
                else -> R.color.accent_member
            }
            b.tvRole.background.setTint(ContextCompat.getColor(ctx, roleColor))
            b.tvRole.setTextColor(Color.BLACK)
        } else {
            b.tvRole.visibility = View.GONE
        }

        val muted = isMuted(msg.author)
        val focused = isFocused(msg.author)
        b.tvAuthor.text = buildString {
            append(msg.author)
            if (focused) append(" ★")
            if (muted) append(" (MUTED)")
        }
        b.tvAuthor.setTextColor(
            ContextCompat.getColor(
                ctx,
                when {
                    muted -> R.color.text_muted
                    focused -> R.color.accent_green
                    else -> R.color.accent_mod
                }
            )
        )
        b.tvTime.text = msg.timestamp
        b.tvMessage.text = msg.text
        b.tvMessage.alpha = if (muted) 0.4f else 1.0f

        val bgHex = when {
            msg.id == activeMessageId -> "#232B45"
            focused -> "#152520"
            position % 2 == 0 -> "#151923"
            else -> "#1A1F2C"
        }
        b.rowRoot.setBackgroundColor(Color.parseColor(bgHex))

        b.btnMuteUser.setColorFilter(
            ContextCompat.getColor(ctx, if (muted) R.color.accent_red else R.color.text_secondary)
        )

        b.userTextArea.setOnClickListener { onUserTap(msg) }
        b.avatarContainer.setOnClickListener { onUserTap(msg) }
        b.btnPlayMsg.setOnClickListener { onPlayClick(msg) }
        b.btnSkipMsgUser.setOnClickListener { onSkipUserClick(msg) }
        b.btnMuteUser.setOnClickListener { onMuteClick(msg) }
    }

    private fun toCircleBitmap(src: Bitmap): Bitmap {
        val size = minOf(src.width, src.height).coerceAtLeast(1)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        paint.shader = shader
        val r = size / 2f
        canvas.drawCircle(r, r, r, paint)
        return out
    }

    class VH(val binding: ItemChatMessageBinding) : RecyclerView.ViewHolder(binding.root)
}
