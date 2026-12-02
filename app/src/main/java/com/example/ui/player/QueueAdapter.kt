package com.example.ui.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.databinding.ItemQueueTrackBinding
import com.example.theme.VeyraTimeFormatter

class QueueAdapter(
    private val onTrackClicked: (Track) -> Unit
) : ListAdapter<Track, QueueAdapter.TrackViewHolder>(TrackDiffCallback) {

    private var activeTrackId: String? = null
    @ColorInt private var accentColor: Int = 0xFFFF2D20.toInt()

    fun updateSelection(trackId: String?, @ColorInt accent: Int) {
        val changed = activeTrackId != trackId || accentColor != accent
        activeTrackId = trackId
        accentColor = accent
        if (changed) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackViewHolder {
        val binding = ItemQueueTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return TrackViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TrackViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TrackViewHolder(
        private val binding: ItemQueueTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track) {
            val context = binding.root.context
            val isActive = track.id == activeTrackId

            binding.tvItemTitle.text = track.title
            binding.tvItemSubtitle.text = "${track.artist} · ${track.album}"
            binding.tvItemDuration.text = VeyraTimeFormatter.formatElapsed(track.durationMs)
            binding.tvItemSourceBadge.text = when {
                track.sourceType == AudioSourceType.LOCAL ->
                    context.getString(R.string.source_badge_local)
                track.isCachedOffline -> "CACHED"
                else -> context.getString(R.string.source_badge_remote)
            }

            binding.activeIndicatorBar.visibility = if (isActive) View.VISIBLE else View.INVISIBLE
            binding.activeIndicatorBar.setBackgroundColor(accentColor)
            binding.tvItemTitle.setTextColor(
                if (isActive) accentColor else context.getColor(R.color.vixy_text_primary)
            )

            binding.root.setOnClickListener { onTrackClicked(track) }
        }
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
