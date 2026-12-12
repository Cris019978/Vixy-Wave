package com.example.ui.player

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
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
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import kotlin.math.max

class QueueAdapter(
    private val onTrackClicked: (Track) -> Unit
) : ListAdapter<Track, QueueAdapter.TrackViewHolder>(TrackDiffCallback) {

    private var activeTrackId: String? = null
    @ColorInt private var accentColor: Int = 0xFFA32D44.toInt()
    @ColorInt private var textPrimaryColor: Int? = null
    @ColorInt private var textSecondaryColor: Int? = null
    @ColorInt private var cardSurfaceColor: Int? = null
    @ColorInt private var cardStrokeColor: Int? = null
    private var downloadProgressMap: Map<String, Float> = emptyMap()
    private var onPositionClicked: ((Int, Track) -> Unit)? = null
    private var onMoreClicked: ((View, Track) -> Unit)? = null

    fun setOnPositionClickedListener(listener: ((Int, Track) -> Unit)?) {
        onPositionClicked = listener
    }

    fun setOnMoreClickedListener(listener: ((View, Track) -> Unit)?) {
        onMoreClicked = listener
    }

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (textPrimaryColor == palette.textPrimary &&
            textSecondaryColor == palette.textSecondary &&
            cardSurfaceColor == palette.elevatedSurface
        ) return
        textPrimaryColor = palette.textPrimary
        textSecondaryColor = palette.textSecondary
        cardSurfaceColor = palette.elevatedSurface
        cardStrokeColor = palette.hairline
        if (itemCount > 0) notifyDataSetChanged()
    }

    fun updateSelection(trackId: String?, @ColorInt accent: Int) {
        val changed = activeTrackId != trackId || accentColor != accent
        activeTrackId = trackId
        accentColor = accent
        if (changed && itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_SELECTION)
        }
    }

    fun updateDownloadProgress(progressMap: Map<String, Float>) {
        if (downloadProgressMap == progressMap) return
        val prev = downloadProgressMap
        downloadProgressMap = progressMap
        if (itemCount <= 0) return
        val changedKeys = (prev.keys + progressMap.keys).filter { prev[it] != progressMap[it] }.toSet()
        if (changedKeys.isEmpty()) return
        for (i in 0 until itemCount) {
            if (getItem(i).id in changedKeys) {
                notifyItemChanged(i, PAYLOAD_DOWNLOAD_PROGRESS)
            }
        }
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
        holder.bind(getItem(position), position, fullBind = true)
    }

    override fun onBindViewHolder(
        holder: TrackViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.any { it == PAYLOAD_SELECTION || it == PAYLOAD_DOWNLOAD_PROGRESS }) {
            holder.bind(getItem(position), position, fullBind = false)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class TrackViewHolder(
        private val binding: ItemQueueTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track, position: Int, fullBind: Boolean = true) {
            val context = binding.root.context
            val isActive = track.id == activeTrackId
            val primaryColor = textPrimaryColor ?: context.getColor(R.color.vixy_text_primary)
            val secondaryColor = textSecondaryColor ?: context.getColor(R.color.vixy_text_secondary)

            val surface = cardSurfaceColor
            val stroke = cardStrokeColor
            if (surface != null && stroke != null) {
                val density = binding.root.resources.displayMetrics.density
                binding.root.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 14f * density
                    setColor(surface)
                    setStroke(max(1, (1f * density).toInt()), stroke)
                }
            }

            if (fullBind) {
                binding.tvItemTitle.text = track.title
                binding.tvItemSubtitle.text = listOf(track.artist, track.album)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                binding.tvItemDuration.text = VeyraTimeFormatter.formatElapsed(track.durationMs)
                TrackSourceIconHelper.bindLogo(binding.ivQueueSourceLogo, track)
                binding.ivItemArtwork.load(track.parsedArtworkUri()) {
                    size(128, 128)
                    crossfade(140)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
                binding.root.setOnClickListener {
                    val posListener = onPositionClicked
                    if (posListener != null) {
                        posListener(position, track)
                    } else {
                        onTrackClicked(track)
                    }
                }
                val moreListener = onMoreClicked
                if (moreListener != null) {
                    binding.btnItemMore.visibility = View.VISIBLE
                    binding.btnItemMore.imageTintList = ColorStateList.valueOf(secondaryColor)
                    binding.btnItemMore.setOnClickListener { anchor ->
                        moreListener(anchor, track)
                    }
                } else {
                    binding.btnItemMore.visibility = View.GONE
                    binding.btnItemMore.setOnClickListener(null)
                }
            }

            val dlProgress = downloadProgressMap[track.id]
            if (dlProgress != null) {
                binding.circularItemDownloadProgress.visibility = View.VISIBLE
                binding.circularItemDownloadProgress.setProgress(dlProgress)
                binding.thinItemDownloadLine.visibility = View.VISIBLE
                binding.thinItemDownloadLine.setProgress(dlProgress)
                binding.thinItemDownloadLine.setColors(
                    trackColor = 0x33B0B5BC,
                    fillColor = accentColor
                )
            } else {
                binding.circularItemDownloadProgress.visibility = View.GONE
                binding.thinItemDownloadLine.visibility = View.GONE
            }

            val badgeText = when {
                dlProgress != null -> context.getString(
                    R.string.badge_downloading_fmt,
                    (dlProgress * 100f).toInt().coerceIn(0, 99)
                )
                isActive -> "SONANDO"
                track.sourceType == AudioSourceType.LOCAL ->
                    context.getString(R.string.source_badge_local)
                track.isCachedOffline -> "CACHED"
                else -> null
            }
            if (badgeText != null) {
                binding.tvItemSourceBadge.visibility = View.VISIBLE
                binding.tvItemSourceBadge.text = badgeText
            } else {
                binding.tvItemSourceBadge.visibility = View.GONE
            }
            binding.activeIndicatorBar.visibility = if (isActive) View.VISIBLE else View.INVISIBLE
            binding.activeIndicatorBar.setBackgroundColor(accentColor)
            binding.tvItemTitle.setTextColor(if (isActive) accentColor else primaryColor)
            binding.tvItemSubtitle.setTextColor(secondaryColor)
            binding.tvItemDuration.setTextColor(secondaryColor)
            binding.tvItemSourceBadge.setTextColor(
                if (isActive || dlProgress != null) accentColor else secondaryColor
            )
        }
    }

    private companion object {
        private const val PAYLOAD_SELECTION = "payload_selection"
        private const val PAYLOAD_DOWNLOAD_PROGRESS = "payload_download_progress"
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
