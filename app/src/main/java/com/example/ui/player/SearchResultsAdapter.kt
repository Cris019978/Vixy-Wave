package com.example.ui.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.net.toUri
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.CatalogSearchItem
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.Track
import com.example.databinding.ItemSearchResultBinding
import com.example.theme.VeyraTimeFormatter

class SearchResultsAdapter(
    private val onPlayTrackClicked: (Track) -> Unit,
    private val onAddTrackToQueueClicked: (Track) -> Unit,
    private val onOpenCollectionClicked: (RemoteMusicCollection) -> Unit,
    private val onAddCollectionToQueueClicked: (RemoteMusicCollection) -> Unit
) : ListAdapter<CatalogSearchItem, SearchResultsAdapter.SearchViewHolder>(SearchDiffCallback) {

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

        fun bind(item: CatalogSearchItem) {
            when (item) {
                is CatalogSearchItem.Song -> {
                    val track = item.track
                    binding.tvSearchTitle.text = track.title
                    val badge = if (track.isCachedOffline) "CACHED" else "YTM"
                    binding.tvSearchSubtitle.text =
                        "${track.artist} · ${VeyraTimeFormatter.formatElapsed(track.durationMs)} · $badge"
                    binding.ivSearchThumb.load(track.parsedArtworkUri()) {
                        crossfade(180)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    binding.root.setOnClickListener { onPlayTrackClicked(track) }
                    binding.btnSearchAddQueue.setOnClickListener { onAddTrackToQueueClicked(track) }
                }
                is CatalogSearchItem.Collection -> {
                    val collection = item.collection
                    binding.tvSearchTitle.text = collection.title
                    binding.tvSearchSubtitle.text =
                        "${collection.kind.labelEs} · ${collection.subtitle}"
                    binding.ivSearchThumb.load(collection.artworkUri?.toUri()) {
                        crossfade(180)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    binding.root.setOnClickListener { onOpenCollectionClicked(collection) }
                    binding.btnSearchAddQueue.setOnClickListener {
                        onAddCollectionToQueueClicked(collection)
                    }
                }
            }
        }
    }

    private object SearchDiffCallback : DiffUtil.ItemCallback<CatalogSearchItem>() {
        override fun areItemsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem): Boolean =
            oldItem == newItem
    }
}
