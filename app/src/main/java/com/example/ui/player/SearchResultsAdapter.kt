package com.example.ui.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.Track
import com.example.databinding.ItemSearchResultBinding
import com.example.theme.VeyraTimeFormatter

class SearchResultsAdapter(
    private val onPlayClicked: (Track) -> Unit,
    private val onAddToQueueClicked: (Track) -> Unit
) : ListAdapter<Track, SearchResultsAdapter.SearchViewHolder>(SearchDiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SearchViewHolder {
        val binding = ItemSearchResultBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SearchViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SearchViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SearchViewHolder(
        private val binding: ItemSearchResultBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(track: Track) {
            binding.tvSearchTitle.text = track.title
            val badge = if (track.isCachedOffline) "CACHED" else "YT"
            binding.tvSearchSubtitle.text =
                "${track.artist} · ${VeyraTimeFormatter.formatElapsed(track.durationMs)} · $badge"

            binding.ivSearchThumb.load(track.parsedArtworkUri()) {
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.root.setOnClickListener { onPlayClicked(track) }
            binding.btnSearchAddQueue.setOnClickListener { onAddToQueueClicked(track) }
        }
    }

    private object SearchDiffCallback : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
