package com.example.hotspotwalkietalkie

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ChatMessage(
    val sender: String,
    val text: String? = null,
    val imagePath: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

data class GroupInfo(
    val name: String,
    val isLocked: Boolean,
    val peerIps: MutableSet<String> = mutableSetOf()
)

class ChatAdapter(
    private val items: MutableList<ChatMessage>,
    private val onImageClick: (String) -> Unit
) : RecyclerView.Adapter<ChatAdapter.MsgViewHolder>() {

    class MsgViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvHeader: TextView = view.findViewById(R.id.tvSenderHeader)
        val tvBody: TextView = view.findViewById(R.id.tvMessageBody)
        val ivImage: ImageView = view.findViewById(R.id.ivMessageImage)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MsgViewHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_chat_message, parent, false)
        return MsgViewHolder(v)
    }

    override fun onBindViewHolder(holder: MsgViewHolder, position: Int) {
        val item = items[position]
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(item.timestamp))
        holder.tvHeader.text = "@${item.sender} • $timeStr"

        if (!item.text.isNullOrEmpty()) {
            holder.tvBody.visibility = View.VISIBLE
            holder.tvBody.text = item.text
        } else {
            holder.tvBody.visibility = View.GONE
        }

        if (!item.imagePath.isNullOrEmpty()) {
            holder.ivImage.visibility = View.VISIBLE
            holder.ivImage.setImageBitmap(BitmapFactory.decodeFile(item.imagePath))
            holder.ivImage.setOnClickListener { onImageClick(item.imagePath) }
        } else {
            holder.ivImage.visibility = View.GONE
            holder.ivImage.setOnClickListener(null)
        }
    }

    override fun getItemCount(): Int = items.size

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        notifyItemInserted(items.size - 1)
    }
}
