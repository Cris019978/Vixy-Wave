package com.example.ui.player

import android.util.TypedValue
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.data.repository.SyncedLyricLine
import com.example.databinding.ItemAmbientLyricLineBinding

class AmbientLyricsAdapter(
    private val onLyricsTapped: () -> Unit
) : ListAdapter<SyncedLyricLine, AmbientLyricsAdapter.AmbientLyricViewHolder>(LineDiffCallback) {

    private var activeIndex: Int = -1
    @ColorInt
    private var activeColor: Int = 0xFFFFFFFF.toInt()
    @ColorInt
    private var inactiveColor: Int = 0x66FFFFFF
    private var isExpanded: Boolean = false

    fun setExpanded(expanded: Boolean) {
        if (isExpanded == expanded) return
        isExpanded = expanded
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount)
        }
    }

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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AmbientLyricViewHolder {
        val binding = ItemAmbientLyricLineBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AmbientLyricViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AmbientLyricViewHolder, position: Int) {
        holder.bind(getItem(position), position == activeIndex)
    }

    inner class AmbientLyricViewHolder(
        private val binding: ItemAmbientLyricLineBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(line: SyncedLyricLine, isActive: Boolean) {
            binding.tvAmbientLyricLine.text = line.text
            binding.tvAmbientLyricLine.setTextColor(
                if (isActive) activeColor else inactiveColor
            )
            val baseSp = if (isExpanded) {
                if (isActive) 25f else 21f
            } else {
                if (isActive) 18.5f else 15.5f
            }
            binding.tvAmbientLyricLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, baseSp)
            binding.tvAmbientLyricLine.alpha = if (isActive) 1f else 0.68f
            binding.tvAmbientLyricLine.setOnClickListener { onLyricsTapped() }
        }
    }

    private object LineDiffCallback : DiffUtil.ItemCallback<SyncedLyricLine>() {
        override fun areItemsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem.timeMs == newItem.timeMs && oldItem.text == newItem.text

        override fun areContentsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem == newItem
    }
}
