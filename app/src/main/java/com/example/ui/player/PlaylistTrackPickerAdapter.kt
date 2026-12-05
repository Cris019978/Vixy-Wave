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
import com.example.data.model.Track
import com.example.databinding.ItemPlaylistPickerTrackBinding

class PlaylistTrackPickerAdapter(
    @ColorInt private val accentColor: Int,
    initialSelectedIds: Set<String> = emptySet(),
    private val onSelectionChanged: (Set<String>) -> Unit
) : ListAdapter<Track, PlaylistTrackPickerAdapter.PickerViewHolder>(TrackDiffCallback) {

    private val selectedIds = initialSelectedIds.toMutableSet()

    fun getSelectedIds(): Set<String> = selectedIds.toSet()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickerViewHolder {
        val binding = ItemPlaylistPickerTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PickerViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PickerViewHolder, position: Int) {
        holder.bind(getItem(position), fullBind = true)
    }

    override fun onBindViewHolder(
        holder: PickerViewHolder,
        position: Int,
        payloads: MutableList<Any>
    ) {
        if (payloads.contains(PAYLOAD_CHECK)) {
            holder.bind(getItem(position), fullBind = false)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    inner class PickerViewHolder(
        private val binding: ItemPlaylistPickerTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track, fullBind: Boolean = true) {
            val isChecked = track.id in selectedIds
            binding.cbPickerSelected.isChecked = isChecked
            binding.cbPickerSelected.buttonTintList = ColorStateList.valueOf(
                if (isChecked) accentColor else 0xFFB5B0AE.toInt()
            )

            if (fullBind) {
                binding.tvPickerTitle.text = track.title
                binding.tvPickerArtist.text = track.artist
                binding.ivPickerArtwork.load(track.parsedArtworkUri()) {
                    size(128, 128)
                    crossfade(120)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            }

            binding.root.setOnClickListener {
                if (track.id in selectedIds) {
                    selectedIds.remove(track.id)
                } else {
                    selectedIds.add(track.id)
                }
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos, PAYLOAD_CHECK)
                }
                onSelectionChanged(selectedIds.toSet())
            }
        }
    }

    private companion object {
        private const val PAYLOAD_CHECK = "payload_check"
    }

    private object TrackDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
