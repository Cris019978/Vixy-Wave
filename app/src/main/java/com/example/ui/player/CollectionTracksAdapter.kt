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
import com.example.data.model.AudioSourceType
import com.example.data.model.Track
import com.example.databinding.ItemCollectionTrackBinding
import com.example.theme.VeyraTimeFormatter

class CollectionTracksAdapter(
    private val onPlayTrackAt: (Int) -> Unit,
    private val onEnqueueTrack: (Track) -> Unit,
    private val onDownloadTrack: (Track) -> Unit
) : ListAdapter<Track, CollectionTracksAdapter.CollectionTrackViewHolder>(TrackDiffCallback) {

    @ColorInt
    private var accentColor: Int = 0xFFA32D44.toInt()
    private var activeTrackId: String? = null
    private var downloadingTrackIds: Set<String> = emptySet()

    fun updateSelection(trackId: String?, @ColorInt accent: Int) {
        if (activeTrackId != trackId || accentColor != accent) {
            activeTrackId = trackId
            accentColor = accent
            notifyDataSetChanged()
        }
    }

    fun updateDownloadingIds(ids: Set<String>) {
        if (downloadingTrackIds != ids) {
            downloadingTrackIds = ids
            notifyDataSetChanged()
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CollectionTrackViewHolder {
        val binding = ItemCollectionTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CollectionTrackViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CollectionTrackViewHolder, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class CollectionTrackViewHolder(
        private val binding: ItemCollectionTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track, index: Int) {
            val isCurrent = track.id == activeTrackId
            val isDownloading = track.id in downloadingTrackIds
            val isLocal = track.sourceType == AudioSourceType.LOCAL
            val isCached = track.isCachedOffline

            binding.tvCollectionIndex.text = "${index + 1}"
            binding.tvCollectionIndex.setTextColor(
                if (isCurrent) accentColor else 0xFFB5B0AE.toInt()
            )
            binding.tvCollectionTrackTitle.text = track.title
            binding.tvCollectionTrackTitle.setTextColor(
                if (isCurrent) accentColor else 0xFFF2F4F3.toInt()
            )
            binding.tvCollectionTrackArtist.text = track.artist
            binding.tvCollectionTrackDuration.text =
                if (track.durationMs > 0L) VeyraTimeFormatter.formatElapsed(track.durationMs) else "--:--"

            binding.ivCollectionTrackArt.load(track.parsedArtworkUri()) {
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            when {
                isLocal -> {
                    binding.btnCollectionTrackDownload.setImageResource(R.drawable.ic_check)
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(0x88F2F4F3.toInt())
                    binding.btnCollectionTrackDownload.alpha = 0.7f
                    binding.btnCollectionTrackDownload.contentDescription =
                        binding.root.context.getString(R.string.style2_menu_local_available)
                }
                isDownloading -> {
                    binding.btnCollectionTrackDownload.setImageResource(R.drawable.ic_download)
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(accentColor)
                    binding.btnCollectionTrackDownload.alpha = 0.45f
                    binding.btnCollectionTrackDownload.contentDescription =
                        binding.root.context.getString(R.string.style2_menu_downloading)
                }
                isCached -> {
                    binding.btnCollectionTrackDownload.setImageResource(R.drawable.ic_check)
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(accentColor)
                    binding.btnCollectionTrackDownload.alpha = 1f
                    binding.btnCollectionTrackDownload.contentDescription =
                        binding.root.context.getString(R.string.style2_menu_downloaded_remove)
                }
                else -> {
                    binding.btnCollectionTrackDownload.setImageResource(R.drawable.ic_download)
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(0xFFB5B0AE.toInt())
                    binding.btnCollectionTrackDownload.alpha = 1f
                    binding.btnCollectionTrackDownload.contentDescription =
                        binding.root.context.getString(R.string.action_download_track)
                }
            }

            binding.root.setOnClickListener { onPlayTrackAt(index) }
            binding.btnCollectionTrackDownload.setOnClickListener { onDownloadTrack(track) }
            binding.btnCollectionTrackAddQueue.setOnClickListener { onEnqueueTrack(track) }
        }
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
