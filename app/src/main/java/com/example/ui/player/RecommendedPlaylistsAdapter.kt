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

/**
 * Displays system-recommended playlists ordered in an adaptive grid of
 * 1:1 rounded-square cards with soft scrims, track-count badges, and play/enqueue actions.
 */
class RecommendedPlaylistsAdapter(
    private val onPlayPlaylist: (RecommendedPlaylist) -> Unit,
    private val onEnqueuePlaylist: (RecommendedPlaylist) -> Unit
) : ListAdapter<RecommendedPlaylist, RecommendedPlaylistsAdapter.PlaylistSquareViewHolder>(
    PlaylistDiffCallback
) {

    @ColorInt
    private var accentColor: Int = 0xFFFF2D20.toInt()

    fun setAccentColor(@ColorInt accent: Int) {
        if (accentColor != accent) {
            accentColor = accent
            notifyDataSetChanged()
        }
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
            binding.tvPlaylistSubtitle.text = playlist.subtitle
            binding.tvPlaylistBadge.text = playlist.badge
            binding.ivPlaylistPlayCircle.imageTintList = ColorStateList.valueOf(accentColor)

            binding.ivPlaylistArtwork.load(playlist.artworkUri) {
                crossfade(220)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onPlayPlaylist(playlist) }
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
