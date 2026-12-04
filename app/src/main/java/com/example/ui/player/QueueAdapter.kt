package com.example.ui.player

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.databinding.ItemQueueTrackBinding
import com.example.theme.VeyraTimeFormatter

class QueueAdapter(
    private val onTrackClicked: (Track) -> Unit
) : ListAdapter<Track, QueueAdapter.TrackViewHolder>(TrackDiffCallback) {

    private var activeTrackId: String? = null
    @ColorInt private var accentColor: Int = 0xFFA32D44.toInt()
    private var onPositionClicked: ((Int, Track) -> Unit)? = null

    fun setOnPositionClickedListener(listener: ((Int, Track) -> Unit)?) {
        onPositionClicked = listener
    }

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
        holder.bind(getItem(position), position)
    }

    inner class TrackViewHolder(
        private val binding: ItemQueueTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track, position: Int) {
            val context = binding.root.context
            val isActive = track.id == activeTrackId

            binding.tvItemTitle.text = track.title
            binding.tvItemSubtitle.text = listOf(track.artist, track.album)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
            binding.tvItemDuration.text = VeyraTimeFormatter.formatElapsed(track.durationMs)
            binding.tvItemSourceBadge.text = when {
                isActive -> "SONANDO"
                track.sourceType == AudioSourceType.LOCAL ->
                    context.getString(R.string.source_badge_local)
                track.isCachedOffline -> "CACHED"
                else -> context.getString(R.string.source_badge_remote)
            }

            binding.ivItemArtwork.load(track.parsedArtworkUri()) {
                crossfade(160)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.activeIndicatorBar.visibility = if (isActive) View.VISIBLE else View.INVISIBLE
            binding.activeIndicatorBar.setBackgroundColor(accentColor)
            binding.tvItemTitle.setTextColor(
                if (isActive) accentColor else context.getColor(R.color.vixy_text_primary)
            )
            binding.tvItemSourceBadge.setTextColor(
                if (isActive) accentColor else context.getColor(R.color.vixy_text_secondary)
            )

            binding.root.setOnClickListener {
                val posListener = onPositionClicked
                if (posListener != null) {
                    posListener(position, track)
                } else {
                    onTrackClicked(track)
                }
            }
        }
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
