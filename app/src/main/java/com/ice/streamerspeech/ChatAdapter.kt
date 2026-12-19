package com.ice.streamerspeech

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.ice.streamerspeech.databinding.ItemChatMessageBinding

class ChatAdapter(
    private val onPlayClick: (ChatMessage) -> Unit,
    private val onSkipUserClick: (ChatMessage) -> Unit,
    private val onMuteClick: (ChatMessage) -> Unit,
    private val onUserTap: (ChatMessage) -> Unit,
    private val isMuted: (String) -> Boolean,
    private val isFocused: (String) -> Boolean
) : RecyclerView.Adapter<ChatAdapter.VH>() {

    private val items = mutableListOf<ChatMessage>()
    var activeMessageId: String? = null
        set(value) {
            field = value
            notifyDataSetChanged()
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
        b.btnPlayMsg.setOnClickListener { onPlayClick(msg) }
        b.btnSkipMsgUser.setOnClickListener { onSkipUserClick(msg) }
        b.btnMuteUser.setOnClickListener { onMuteClick(msg) }
    }

    class VH(val binding: ItemChatMessageBinding) : RecyclerView.ViewHolder(binding.root)
}
