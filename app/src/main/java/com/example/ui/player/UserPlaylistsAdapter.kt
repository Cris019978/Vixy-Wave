package com.example.ui.player

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.UserPlaylist
import com.example.databinding.ItemRecommendedSquareCardBinding

/**
 * Displays user-created playlists in Biblioteca using Vixy's rounded square playlist cards.
 */
class UserPlaylistsAdapter(
    private val onOpenPlaylist: (UserPlaylist) -> Unit,
    private val onPlayPlaylist: (UserPlaylist) -> Unit,
    private val onEnqueuePlaylist: (UserPlaylist) -> Unit
) : ListAdapter<UserPlaylist, UserPlaylistsAdapter.UserPlaylistViewHolder>(UserPlaylistDiffCallback) {

    @ColorInt
    private var accentColor: Int = 0xFFA32D44.toInt()

    fun setAccentColor(@ColorInt accent: Int) {
        if (accentColor != accent) {
            accentColor = accent
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount, PAYLOAD_ACCENT)
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): UserPlaylistViewHolder {
        val binding = ItemRecommendedSquareCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return UserPlaylistViewHolder(binding)
    }

    override fun onBindViewHolder(holder: UserPlaylistViewHolder, position: Int) {
        holder.bind(getItem(position), fullBind = true)
    }

    override fun onBindViewHolder(
        holder: UserPlaylistViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_ACCENT)) {
            holder.bind(getItem(position), fullBind = false)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class UserPlaylistViewHolder(
        private val binding: ItemRecommendedSquareCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(playlist: UserPlaylist, fullBind: Boolean = true) {
            binding.ivPlaylistPlayCircle.imageTintList = ColorStateList.valueOf(accentColor)
            if (!fullBind) return

            val countText = binding.root.context.getString(
                R.string.library_track_count_fmt,
                playlist.trackCount
            )
            binding.tvPlaylistTitle.text = playlist.name
            binding.tvPlaylistSubtitle.text = countText
            binding.tvPlaylistBadge.text = "PLAYLIST"

            binding.ivPlaylistArtwork.load(playlist.artworkUri) {
                size(256, 256)
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onOpenPlaylist(playlist) }
            binding.ivPlaylistPlayCircle.setOnClickListener { onPlayPlaylist(playlist) }
            binding.btnPlaylistQueue.setOnClickListener { onEnqueuePlaylist(playlist) }
        }
    }

    private companion object {
        private const val PAYLOAD_ACCENT = "payload_accent"
    }

    private object UserPlaylistDiffCallback : DiffUtil.ItemCallback<UserPlaylist>() {
        override fun areItemsTheSame(oldItem: UserPlaylist, newItem: UserPlaylist): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: UserPlaylist, newItem: UserPlaylist): Boolean =
            oldItem == newItem
    }
}
