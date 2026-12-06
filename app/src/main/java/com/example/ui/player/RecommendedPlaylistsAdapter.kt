package com.example.ui.player

import android.content.res.ColorStateList
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.RecommendedPlaylist
import com.example.databinding.ItemRecommendedSquareCardBinding
import com.example.theme.VeyraResolvedColors

/**
 * Displays recommended playlists in an adaptive horizontal card carousel.
 * Tapping the card opens the Playlist/Collection Detail view; tapping Play starts playback directly.
 */
class RecommendedPlaylistsAdapter(
    private val onOpenPlaylist: (RecommendedPlaylist) -> Unit,
    private val onPlayPlaylist: (RecommendedPlaylist) -> Unit,
    private val onEnqueuePlaylist: (RecommendedPlaylist) -> Unit
) : ListAdapter<RecommendedPlaylist, RecommendedPlaylistsAdapter.PlaylistSquareViewHolder>(
    PlaylistDiffCallback
) {

    @ColorInt
    private var accentColor: Int = 0xFFA32D44.toInt()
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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistSquareViewHolder {
        val binding = ItemRecommendedSquareCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PlaylistSquareViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PlaylistSquareViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PlaylistSquareViewHolder(
        private val binding: ItemRecommendedSquareCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(playlist: RecommendedPlaylist) {
            binding.tvPlaylistTitle.text = playlist.title
            binding.tvPlaylistTitle.setTextColor(primaryTextColor)
            binding.tvPlaylistSubtitle.text = playlist.subtitle
            binding.tvPlaylistSubtitle.setTextColor(secondaryTextColor)
            binding.tvPlaylistBadge.text = playlist.badge
            binding.ivPlaylistPlayCircle.imageTintList = ColorStateList.valueOf(accentColor)

            binding.ivPlaylistArtwork.load(playlist.artworkUri) {
                crossfade(220)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onOpenPlaylist(playlist) }
            binding.ivPlaylistPlayCircle.setOnClickListener { onPlayPlaylist(playlist) }
            binding.btnPlaylistQueue.setOnClickListener { onEnqueuePlaylist(playlist) }
        }
    }

    private object PlaylistDiffCallback : DiffUtil.ItemCallback<RecommendedPlaylist>() {
        override fun areItemsTheSame(
            oldItem: RecommendedPlaylist,
            newItem: RecommendedPlaylist
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: RecommendedPlaylist,
            newItem: RecommendedPlaylist
        ): Boolean = oldItem == newItem
    }
}

class GridSpacingItemDecoration(
    private val spanCount: Int,
    private val spacingPx: Int
) : RecyclerView.ItemDecoration() {

    override fun getItemOffsets(
        outRect: Rect,
        view: View,
        parent: RecyclerView,
        state: RecyclerView.State
    ) {
        val position = parent.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return

        val column = position % spanCount
        outRect.left = column * spacingPx / spanCount
        outRect.right = spacingPx - (column + 1) * spacingPx / spanCount
        if (position >= spanCount) {
            outRect.top = spacingPx
        }
    }
}
