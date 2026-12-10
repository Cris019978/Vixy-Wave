package com.example.ui.player

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.data.repository.SyncedLyricLine
import com.example.databinding.ItemStyle4LyricLineBinding
import kotlin.math.abs

class Style4LyricsAdapter(
    private val onLineClicked: (SyncedLyricLine) -> Unit
) : ListAdapter<SyncedLyricLine, Style4LyricsAdapter.Style4LyricViewHolder>(LineDiffCallback) {

    private var activeIndex: Int = -1
    private var activeSweepFraction: Float = 0f

    fun updateActiveSweep(index: Int, sweepFraction: Float) {
        val clamped = sweepFraction.coerceIn(0f, 1f)
        if (activeIndex != index) {
            val prev = activeIndex
            activeIndex = index
            activeSweepFraction = clamped
            if (prev in 0 until itemCount) {
                notifyItemChanged(prev, PAYLOAD_RESET)
            }
            if (index in 0 until itemCount) {
                notifyItemChanged(index, PAYLOAD_SWEEP)
            }
        } else if (index in 0 until itemCount && abs(activeSweepFraction - clamped) >= 0.004f) {
            activeSweepFraction = clamped
            notifyItemChanged(index, PAYLOAD_SWEEP)
        }
    }

    fun resetActiveState() {
        val prev = activeIndex
        activeIndex = -1
        activeSweepFraction = 0f
        if (prev in 0 until itemCount) {
            notifyItemChanged(prev, PAYLOAD_RESET)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Style4LyricViewHolder {
        val binding = ItemStyle4LyricLineBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return Style4LyricViewHolder(binding)
    }

    override fun onBindViewHolder(holder: Style4LyricViewHolder, position: Int) {
        holder.bind(
            line = getItem(position),
            isActive = position == activeIndex,
            sweepFraction = if (position == activeIndex) activeSweepFraction else 0f
        )
    }

    override fun onBindViewHolder(
        holder: Style4LyricViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        val isActive = position == activeIndex
        holder.applySweep(
            isActive = isActive,
            sweepFraction = if (isActive) activeSweepFraction else 0f
        )
    }

    inner class Style4LyricViewHolder(
        private val binding: ItemStyle4LyricLineBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(line: SyncedLyricLine, isActive: Boolean, sweepFraction: Float) {
            binding.tvStyle4LyricLine.text = line.text
            binding.tvStyle4LyricLine.setSweepColors(BASE_COLOR, Color.WHITE)
            applySweep(isActive, sweepFraction)
            binding.tvStyle4LyricLine.setOnClickListener { onLineClicked(line) }
        }

        fun applySweep(isActive: Boolean, sweepFraction: Float) {
            binding.tvStyle4LyricLine.setSweepState(
                enabled = isActive,
                fraction = if (isActive) sweepFraction else 0f
            )
        }
    }

    private object LineDiffCallback : DiffUtil.ItemCallback<SyncedLyricLine>() {
        override fun areItemsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem.timeMs == newItem.timeMs && oldItem.text == newItem.text

        override fun areContentsTheSame(oldItem: SyncedLyricLine, newItem: SyncedLyricLine): Boolean =
            oldItem == newItem
    }

    companion object {
        private const val BASE_COLOR = 0x55FFFFFF
        private const val PAYLOAD_SWEEP = "payload_sweep"
        private const val PAYLOAD_RESET = "payload_reset"
    }
}
