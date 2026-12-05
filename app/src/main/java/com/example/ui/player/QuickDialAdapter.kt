package com.example.ui.player

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.Track
import com.example.databinding.ItemQuickDialCardBinding
import com.example.databinding.ItemQuickDialShuffleBinding

sealed interface QuickDialItem {
    val stableId: String

    data class TrackTile(val track: Track) : QuickDialItem {
        override val stableId: String get() = "qd_${track.id}"
    }

    data object ShuffleTile : QuickDialItem {
        override val stableId: String get() = "qd_shuffle_tile"
    }
}

/**
 * 3-column rounded-square speed-dial grid for Vixy Home ("Pulso rápido"),
 * blending top played tracks with an accented Shuffle Mix tile.
 */
class QuickDialAdapter(
    private val onTrackClicked: (Track) -> Unit,
    private val onShuffleClicked: () -> Unit
) : ListAdapter<QuickDialItem, RecyclerView.ViewHolder>(QuickDialDiffCallback) {

    @ColorInt
    private var accentColor: Int = 0xFFFF2D20.toInt()

    fun setAccentColor(@ColorInt accent: Int) {
        if (accentColor != accent) {
            accentColor = accent
            notifyDataSetChanged()
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is QuickDialItem.TrackTile -> VIEW_TYPE_TRACK
        QuickDialItem.ShuffleTile -> VIEW_TYPE_SHUFFLE
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_SHUFFLE -> ShuffleViewHolder(
                ItemQuickDialShuffleBinding.inflate(inflater, parent, false)
            )
            else -> TrackTileViewHolder(
                ItemQuickDialCardBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is QuickDialItem.TrackTile -> (holder as TrackTileViewHolder).bind(item.track)
            QuickDialItem.ShuffleTile -> (holder as ShuffleViewHolder).bind()
        }
    }

    inner class TrackTileViewHolder(
        private val binding: ItemQuickDialCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track) {
            binding.tvQuickDialTitle.text = track.title
            if (track.playCount > 0) {
                binding.tvQuickDialBadge.visibility = View.VISIBLE
                binding.tvQuickDialBadge.text = "${track.playCount}×"
                binding.tvQuickDialBadge.setTextColor(accentColor)
            } else {
                binding.tvQuickDialBadge.visibility = View.GONE
            }

            binding.ivQuickDialArt.load(track.parsedArtworkUri()) {
                size(256, 256)
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onTrackClicked(track) }
        }
    }

    inner class ShuffleViewHolder(
        private val binding: ItemQuickDialShuffleBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind() {
            val tintedFill = Color.argb(
                148,
                (Color.red(accentColor) * 0.55f).toInt(),
                (Color.green(accentColor) * 0.55f).toInt(),
                (Color.blue(accentColor) * 0.55f).toInt()
            )
            val tintedStroke = Color.argb(
                140,
                Color.red(accentColor),
                Color.green(accentColor),
                Color.blue(accentColor)
            )
            binding.cardQuickShuffle.setCardBackgroundColor(tintedFill)
            binding.cardQuickShuffle.strokeColor = tintedStroke
            binding.root.setOnClickListener { onShuffleClicked() }
        }
    }

    private object QuickDialDiffCallback : DiffUtil.ItemCallback<QuickDialItem>() {
        override fun areItemsTheSame(oldItem: QuickDialItem, newItem: QuickDialItem): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: QuickDialItem, newItem: QuickDialItem): Boolean =
            oldItem == newItem
    }

    private companion object {
        const val VIEW_TYPE_TRACK = 0
        const val VIEW_TYPE_SHUFFLE = 1
    }
}
