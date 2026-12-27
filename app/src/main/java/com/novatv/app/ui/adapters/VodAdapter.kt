package com.novatv.app.ui.adapters

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.novatv.app.R
import com.novatv.app.data.MediaItem
import com.novatv.app.databinding.ItemVodBinding
import java.util.Locale

class VodAdapter(
    private var items: List<MediaItem>,
    private val onClick: (MediaItem) -> Unit
) : RecyclerView.Adapter<VodAdapter.VH>() {

    class VH(val b: ItemVodBinding) : RecyclerView.ViewHolder(b.root)

    fun submit(newItems: List<MediaItem>) {
        val old = items
        items = newItems
        // More titles at the end: what is on the screen stays as it is.
        val grew = old.isNotEmpty() && newItems.size >= old.size && old.indices.all { old[it] === newItems[it] || old[it].pageUrl == newItems[it].pageUrl }
        if (!grew) notifyDataSetChanged()
        else if (newItems.size > old.size) notifyItemRangeInserted(old.size, newItems.size - old.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemVodBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(b)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.b.tvVodName.text = if (item.year.isNotBlank()) "${item.title} (${item.year})" else item.title
        if (item.rating > 0.0) {
            holder.b.ratingBadge.visibility = View.VISIBLE
            holder.b.tvVodRating.text = String.format(Locale.US, "%.1f", item.rating)
        } else if (item.source.isNotBlank()) {
            holder.b.ratingBadge.visibility = View.VISIBLE
            holder.b.tvVodRating.text = item.source
        } else {
            holder.b.ratingBadge.visibility = View.GONE
        }
        holder.b.imgVodIcon.load(item.imageUrl.ifBlank { null }) {
            crossfade(!com.novatv.app.data.UiPrefs.reduceMotion(holder.itemView.context))
            placeholder(R.drawable.ic_placeholder_logo_padded)
            error(R.drawable.ic_placeholder_logo_padded)
        }
        holder.b.vodItemRoot.setOnClickListener { onClick(item) }
    }
}
