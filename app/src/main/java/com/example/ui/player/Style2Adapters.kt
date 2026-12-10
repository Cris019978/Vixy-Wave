package com.example.ui.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.Track
import com.example.data.repository.SyncedLyricLine
import com.example.databinding.ItemStyle2LyricLineBinding
import com.example.databinding.ItemStyle2QueueTrackBinding

data class Style2QueueRow(
    val originalIndex: Int,
    val track: Track
)

class Style2QueueAdapter(
    private val onPlayItem: (Style2QueueRow) -> Unit,
    private val onMoveUpItem: (Style2QueueRow) -> Unit,
    private val onRemoveItem: (Style2QueueRow) -> Unit
) : ListAdapter<Style2QueueRow, Style2QueueAdapter.QueueRowViewHolder>(RowDiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): QueueRowViewHolder {
        val binding = ItemStyle2QueueTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return QueueRowViewHolder(binding)
    }

    override fun onBindViewHolder(holder: QueueRowViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class QueueRowViewHolder(
        private val binding: ItemStyle2QueueTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: Style2QueueRow) {
            val track = row.track
            binding.tvStyle2QueueTitle.text = track.title
            binding.tvStyle2QueueArtist.text = track.artist
            binding.ivStyle2QueueArt.load(track.parsedArtworkUri()) {
                crossfade(160)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
            binding.root.setOnClickListener { onPlayItem(row) }
            binding.btnStyle2QueueMoveUp.setOnClickListener { onMoveUpItem(row) }
            binding.btnStyle2QueueRemove.setOnClickListener { onRemoveItem(row) }
        }
    }

    private object RowDiffCallback : DiffUtil.ItemCallback<Style2QueueRow>() {
        override fun areItemsTheSame(oldItem: Style2QueueRow, newItem: Style2QueueRow): Boolean =
            oldItem.track.id == newItem.track.id && oldItem.originalIndex == newItem.originalIndex

        override fun areContentsTheSame(oldItem: Style2QueueRow, newItem: Style2QueueRow): Boolean =
            oldItem == newItem
    }
}

class Style2LyricsAdapter(
    private val onLineClicked: (SyncedLyricLine) -> Unit
) : ListAdapter<SyncedLyricLine, Style2LyricsAdapter.LyricLineViewHolder>(LineDiffCallback) {

    private var activeIndex: Int = -1
    @ColorInt
    private var activeColor: Int = 0xFFFFFFFF.toInt()
    @ColorInt
    private var inactiveColor: Int = 0x66FFFFFF

    fun setActiveLine(
        index: Int,
        @ColorInt highlightColor: Int = 0xFFFFFFFF.toInt(),
        @ColorInt dimColor: Int = 0x66FFFFFF
    ) {
        if (activeIndex == index && activeColor == highlightColor && inactiveColor == dimColor) return
        val prev = activeIndex
        val colorsChanged = activeColor != highlightColor || inactiveColor != dimColor
        activeIndex = index
        activeColor = highlightColor
        inactiveColor = dimColor
        if (colorsChanged) {
            notifyItemRangeChanged(0, itemCount)
        } else {
            if (prev in 0 until itemCount) notifyItemChanged(prev)
            if (index in 0 until itemCount) notifyItemChanged(index)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): LyricLineViewHolder {
        val binding = ItemStyle2LyricLineBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return LyricLineViewHolder(binding)
    }

    override fun onBindViewHolder(holder: LyricLineViewHolder, position: Int) {
        holder.bind(getItem(position), position == activeIndex)
    }

    inner class LyricLineViewHolder(
        private val binding: ItemStyle2LyricLineBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(line: SyncedLyricLine, isActive: Boolean) {
            binding.tvStyle2LyricLine.text = line.text
            binding.tvStyle2LyricLine.setTextColor(
                if (isActive) activeColor else inactiveColor
            )
            binding.tvStyle2LyricLine.alpha = if (isActive) 1f else 0.72f
            binding.tvStyle2LyricLine.scaleX = if (isActive) 1.02f else 1f
            binding.tvStyle2LyricLine.scaleY = if (isActive) 1.02f else 1f
            binding.tvStyle2LyricLine.pivotX = 0f
            binding.tvStyle2LyricLine.setOnClickListener { onLineClicked(line) }
        }
    }

    private object LineDiffCallback : DiffUtil.ItemCallback<SyncedLyricLine>() {
        override fun areItemsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem.timeMs == newItem.timeMs && oldItem.text == newItem.text

        override fun areContentsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem == newItem
    }
}
