package com.example.ui.player

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.core.net.toUri
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.Track
import com.example.databinding.ItemArtistReleaseBinding
import com.example.databinding.ItemArtistTrackBinding
import com.example.theme.VeyraResolvedColors

sealed interface ArtistReleaseUiItem {
    val stableId: String
    val title: String
    val subtitle: String
    val artworkUri: String?

    data class RemoteAlbum(val collection: RemoteMusicCollection) : ArtistReleaseUiItem {
        override val stableId: String = "remote_${collection.browseId}"
        override val title: String = collection.title
        override val subtitle: String = collection.subtitle.ifBlank { collection.title }
        override val artworkUri: String? = collection.artworkUri
    }

    data class LocalAlbum(
        val key: String,
        override val title: String,
        override val subtitle: String,
        override val artworkUri: String?,
        val tracks: List<Track>
    ) : ArtistReleaseUiItem {
        override val stableId: String = "local_$key"
    }
}

class ArtistReleasesAdapter(
    private val onReleaseClicked: (ArtistReleaseUiItem) -> Unit
) : ListAdapter<ArtistReleaseUiItem, ArtistReleasesAdapter.ReleaseViewHolder>(ReleaseDiff) {

    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary && secondaryTextColor == palette.textSecondary) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ReleaseViewHolder {
        val binding = ItemArtistReleaseBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ReleaseViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ReleaseViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ReleaseViewHolder(
        private val binding: ItemArtistReleaseBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: ArtistReleaseUiItem) {
            binding.tvArtistReleaseTitle.text = item.title
            binding.tvArtistReleaseTitle.setTextColor(primaryTextColor)
            binding.tvArtistReleaseSubtitle.text = item.subtitle
            binding.tvArtistReleaseSubtitle.setTextColor(secondaryTextColor)

            binding.ivArtistReleaseArt.load(item.artworkUri?.toUri()) {
                size(320, 320)
                crossfade(180)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.artistReleaseRoot.setOnClickListener { onReleaseClicked(item) }
        }
    }

    private object ReleaseDiff : DiffUtil.ItemCallback<ArtistReleaseUiItem>() {
        override fun areItemsTheSame(oldItem: ArtistReleaseUiItem, newItem: ArtistReleaseUiItem): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: ArtistReleaseUiItem, newItem: ArtistReleaseUiItem): Boolean =
            oldItem == newItem
    }
}

class ArtistTopTracksAdapter(
    private val onTrackClicked: (Int, Track) -> Unit,
    private val onMoreClicked: (View, Track) -> Unit
) : ListAdapter<Track, ArtistTopTracksAdapter.TrackViewHolder>(TrackDiff) {

    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()
    @ColorInt private var accentColor: Int = 0xFFFF6D3F.toInt()
    private var playingTrackId: String? = null

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary &&
            secondaryTextColor == palette.textSecondary &&
            accentColor == palette.accent
        ) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        accentColor = palette.accent
        if (itemCount > 0) notifyDataSetChanged()
    }

    fun updatePlayingTrack(trackId: String?) {
        if (playingTrackId == trackId) return
        playingTrackId = trackId
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TrackViewHolder {
        val binding = ItemArtistTrackBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return TrackViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TrackViewHolder, position: Int) {
        holder.bind(position, getItem(position))
    }

    inner class TrackViewHolder(
        private val binding: ItemArtistTrackBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(position: Int, track: Track) {
            val isCurrent = track.id == playingTrackId
            binding.tvArtistTrackTitle.text = track.title
            binding.tvArtistTrackTitle.setTextColor(if (isCurrent) accentColor else primaryTextColor)
            binding.tvArtistTrackSubtitle.text = track.artist
            binding.tvArtistTrackSubtitle.setTextColor(secondaryTextColor)
            binding.btnArtistTrackMore.imageTintList = ColorStateList.valueOf(secondaryTextColor)
            TrackSourceIconHelper.bindLogo(binding.ivArtistTrackSourceLogo, track)

            binding.ivArtistTrackArt.load(track.parsedArtworkUri()) {
                size(160, 160)
                crossfade(160)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }

            binding.artistTrackRowRoot.setOnClickListener { onTrackClicked(position, track) }
            binding.btnArtistTrackMore.setOnClickListener { anchor -> onMoreClicked(anchor, track) }
        }
    }

    private object TrackDiff : DiffUtil.ItemCallback<Track>() {
        override fun areItemsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: Track, newItem: Track): Boolean = oldItem == newItem
    }
}
