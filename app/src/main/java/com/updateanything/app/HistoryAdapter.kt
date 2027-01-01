package com.updateanything.app

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.imageview.ShapeableImageView

data class HistoryItem(
    val app: AppSource,
    val versionChange: String,
    val timestampText: String,
    val timestampMs: Long
)

class HistoryAdapter(
    private val context: Context
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private var items: List<HistoryItem> = emptyList()

    fun submitList(newItems: List<HistoryItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    inner class VH(v: View) : RecyclerView.ViewHolder(v) {
        val tvIcon: TextView = v.findViewById(R.id.tvHistIcon)
        val ivIcon: ShapeableImageView = v.findViewById(R.id.ivHistIcon)
        val tvAppName: TextView = v.findViewById(R.id.tvHistAppName)
        val tvTime: TextView = v.findViewById(R.id.tvHistTime)
        val tvVersionPill: TextView = v.findViewById(R.id.tvHistVersionPill)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_history, parent, false)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val icon = ApkUpdater.getAppIcon(context, item.app)
        if (icon != null) {
            holder.ivIcon.setImageDrawable(icon)
            holder.ivIcon.visibility = View.VISIBLE
            holder.tvIcon.visibility = View.GONE
        } else {
            holder.tvIcon.text = item.app.name.firstOrNull()?.uppercase() ?: "A"
            holder.tvIcon.visibility = View.VISIBLE
            holder.ivIcon.visibility = View.GONE
        }
        holder.tvAppName.text = item.app.name
        holder.tvTime.text = item.timestampText
        holder.tvVersionPill.text = item.versionChange
    }

    companion object {
        fun buildItems(apps: List<AppSource>): List<HistoryItem> {
            return apps.flatMap { app ->
                app.updateHistory.map { raw ->
                    val parts = raw.split("•")
                    val verChange = parts.firstOrNull()?.trim().orEmpty().ifBlank { "Updated" }
                    val timeStr = if (parts.size > 1) parts.drop(1).joinToString("•").trim() else ""
                    val ts = ApkUpdater.parseTimestamp(timeStr)
                    HistoryItem(
                        app = app,
                        versionChange = verChange,
                        timestampText = timeStr.ifBlank { "Recently" },
                        timestampMs = ts
                    )
                }
            }.sortedByDescending { it.timestampMs }
        }
    }
}

