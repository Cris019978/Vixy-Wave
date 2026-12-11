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
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter

class CollectionTracksAdapter(
    private val onPlayTrackAt: (Int) -> Unit,
    private val onEnqueueTrack: (Track) -> Unit,
    private val onDownloadTrack: (Track) -> Unit
) : ListAdapter<Track, CollectionTracksAdapter.CollectionTrackViewHolder>(TrackDiffCallback) {

    @ColorInt
    private var accentColor: Int = 0xFFA32D44.toInt()
    @ColorInt
    private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt
    private var secondaryTextColor: Int = 0xFFB5B0AE.toInt()
    private var activeTrackId: String? = null
    private var downloadingTrackIds: Set<String> = emptySet()
    private var onTrackLongClick: ((Track) -> Unit)? = null

    fun setOnTrackLongClickListener(listener: ((Track) -> Unit)?) {
        onTrackLongClick = listener
    }

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary && secondaryTextColor == palette.textSecondary) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    fun updateSelection(trackId: String?, @ColorInt accent: Int) {
        if (activeTrackId != trackId || accentColor != accent) {
            activeTrackId = trackId
            accentColor = accent
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATUS_OR_SELECTION)
            }
        }
    }

    fun updateDownloadingIds(ids: Set<String>) {
        if (downloadingTrackIds != ids) {
            downloadingTrackIds = ids
            if (itemCount > 0) {
                notifyItemRangeChanged(0, itemCount, PAYLOAD_STATUS_OR_SELECTION)
            }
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
        holder.bind(getItem(position), position, fullBind = true)
    }

    override fun onBindViewHolder(
        holder: CollectionTrackViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_STATUS_OR_SELECTION)) {
            holder.bind(getItem(position), position, fullBind = false)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class CollectionTrackViewHolder(
        private val binding: ItemCollectionTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track, index: Int, fullBind: Boolean = true) {
            val isCurrent = track.id == activeTrackId
            val isDownloading = track.id in downloadingTrackIds
            val isLocal = track.sourceType == AudioSourceType.LOCAL
            val isCached = track.isCachedOffline

            binding.tvCollectionIndex.text = "${index + 1}"
            binding.tvCollectionIndex.setTextColor(
                if (isCurrent) accentColor else secondaryTextColor
            )
            binding.tvCollectionTrackTitle.setTextColor(
                if (isCurrent) accentColor else primaryTextColor
            )
            binding.tvCollectionTrackArtist.setTextColor(secondaryTextColor)
            binding.tvCollectionTrackDuration.setTextColor(secondaryTextColor)
            binding.btnCollectionTrackAddQueue.imageTintList = ColorStateList.valueOf(secondaryTextColor)

            if (fullBind) {
                binding.tvCollectionTrackTitle.text = track.title
                binding.tvCollectionTrackArtist.text = track.artist
                binding.tvCollectionTrackDuration.text =
                    if (track.durationMs > 0L) VeyraTimeFormatter.formatElapsed(track.durationMs) else "--:--"
                TrackSourceIconHelper.bindLogo(binding.ivCollectionSourceLogo, track)

                binding.ivCollectionTrackArt.load(track.parsedArtworkUri()) {
                    size(128, 128)
                    crossfade(160)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }

                binding.root.setOnClickListener { onPlayTrackAt(index) }
                binding.root.setOnLongClickListener {
                    val listener = onTrackLongClick ?: return@setOnLongClickListener false
                    listener.invoke(track)
                    true
                }
                binding.btnCollectionTrackAddQueue.setOnClickListener { onEnqueueTrack(track) }
            }

            when {
                isLocal -> {
                    binding.btnCollectionTrackDownload.setImageResource(R.drawable.ic_check)
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(secondaryTextColor)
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
                    binding.btnCollectionTrackDownload.imageTintList = ColorStateList.valueOf(secondaryTextColor)
                    binding.btnCollectionTrackDownload.alpha = 1f
                    binding.btnCollectionTrackDownload.contentDescription =
                        binding.root.context.getString(R.string.action_download_track)
                }
            }

            binding.btnCollectionTrackDownload.setOnClickListener { onDownloadTrack(track) }
        }
    }

    private companion object {
        private const val PAYLOAD_STATUS_OR_SELECTION = "payload_status_or_selection"
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
