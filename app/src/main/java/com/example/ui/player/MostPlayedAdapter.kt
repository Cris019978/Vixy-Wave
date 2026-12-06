package com.example.ui.player

import android.content.res.ColorStateList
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
import com.example.databinding.ItemMostPlayedCardBinding
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter

class MostPlayedAdapter(
    private val onTrackClicked: (Track) -> Unit
) : ListAdapter<Track, MostPlayedAdapter.MostPlayedViewHolder>(MostPlayedDiffCallback) {

    @ColorInt
    private var accentColor: Int = 0xFFFF2D20.toInt()
    @ColorInt
    private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt
    private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()

    fun setAccentColor(@ColorInt accent: Int) {
        if (accentColor != accent) {
            accentColor = accent
            notifyDataSetChanged()
        }
    }

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary && secondaryTextColor == palette.textSecondary) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MostPlayedViewHolder {
        val binding = ItemMostPlayedCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return MostPlayedViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MostPlayedViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class MostPlayedViewHolder(
        private val binding: ItemMostPlayedCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track) {
            binding.tvMostPlayedTitle.text = track.title
            binding.tvMostPlayedTitle.setTextColor(primaryTextColor)
            val duration = track.durationMs.takeIf { it > 0L }
                ?.let { " · ${VeyraTimeFormatter.formatElapsed(it)}" }
                .orEmpty()
            binding.tvMostPlayedArtist.text = "${track.artist}$duration"
            binding.tvMostPlayedArtist.setTextColor(secondaryTextColor)

            if (track.playCount > 0) {
                binding.tvPlayCountBadge.visibility = View.VISIBLE
                binding.tvPlayCountBadge.text = "${track.playCount}×"
                binding.tvPlayCountBadge.setTextColor(accentColor)
            } else {
                binding.tvPlayCountBadge.visibility = View.GONE
            }

            binding.ivMostPlayedStar.visibility =
                if (track.isFavorite || track.playCount > 0) View.VISIBLE else View.GONE
            binding.ivMostPlayedStar.imageTintList = ColorStateList.valueOf(accentColor)

            binding.ivMostPlayedArt.load(track.parsedArtworkUri()) {
                size(256, 256)
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onTrackClicked(track) }
        }
    }

    private object MostPlayedDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
