package com.example.ui.player

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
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
import com.example.data.model.CatalogSearchItem
import com.example.data.model.RemoteArtistResult
import com.example.data.model.RemoteMusicCollection
import com.example.data.model.SearchSectionKind
import com.example.data.model.Track
import com.example.databinding.ItemSearchResultBinding
import com.example.databinding.ItemSearchSectionHeaderBinding
import com.example.theme.VeyraResolvedColors
import com.example.theme.VeyraTimeFormatter
import com.google.android.material.shape.RelativeCornerSize
import com.google.android.material.shape.ShapeAppearanceModel
import kotlin.math.max

class SearchResultsAdapter(
    private val onPlayTrackClicked: (Track) -> Unit,
    private val onAddTrackToQueueClicked: (Track) -> Unit,
    private val onOpenCollectionClicked: (RemoteMusicCollection) -> Unit,
    private val onAddCollectionToQueueClicked: (RemoteMusicCollection) -> Unit,
    private val onOpenArtistClicked: (RemoteArtistResult) -> Unit = {}
) : ListAdapter<CatalogSearchItem, RecyclerView.ViewHolder>(SearchDiffCallback) {

    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()
    @ColorInt private var cardSurfaceColor: Int = 0xFF18181A.toInt()
    @ColorInt private var cardStrokeColor: Int = 0x22FFFFFF

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary && cardSurfaceColor == palette.elevatedSurface) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        cardSurfaceColor = palette.elevatedSurface
        cardStrokeColor = palette.hairline
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is CatalogSearchItem.SectionHeader -> VIEW_TYPE_HEADER
        else -> VIEW_TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(ItemSearchSectionHeaderBinding.inflate(inflater, parent, false))
        } else {
            SearchViewHolder(ItemSearchResultBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is CatalogSearchItem.SectionHeader -> (holder as HeaderViewHolder).bind(item)
            else -> (holder as SearchViewHolder).bind(item)
        }
    }

    inner class HeaderViewHolder(
        private val binding: ItemSearchSectionHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(item: CatalogSearchItem.SectionHeader) {
            binding.tvSearchSectionHeader.setTextColor(secondaryTextColor)
            binding.tvSearchSectionHeader.setText(
                when (item.kind) {
                    SearchSectionKind.RELATED_ARTISTS -> R.string.search_related_artists_header
                    SearchSectionKind.NEARBY_SONGS -> R.string.search_nearby_songs_header
                }
            )
        }
    }

    inner class SearchViewHolder(
        private val binding: ItemSearchResultBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val smallThumbShape: ShapeAppearanceModel by lazy {
            val radiusPx = 16f * binding.root.resources.displayMetrics.density
            ShapeAppearanceModel.builder().setAllCornerSizes(radiusPx).build()
        }

        private val circleShape: ShapeAppearanceModel by lazy {
            ShapeAppearanceModel.builder().setAllCornerSizes(RelativeCornerSize(0.5f)).build()
        }

        fun bind(item: CatalogSearchItem) {
            val density = binding.root.resources.displayMetrics.density
            binding.root.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 14f * density
                setColor(cardSurfaceColor)
                setStroke(max(1, (1f * density).toInt()), cardStrokeColor)
            }
            binding.tvSearchTitle.setTextColor(primaryTextColor)
            binding.tvSearchSubtitle.setTextColor(secondaryTextColor)
            binding.btnSearchAddQueue.imageTintList = ColorStateList.valueOf(secondaryTextColor)

            when (item) {
                is CatalogSearchItem.Song -> {
                    val track = item.track
                    binding.ivSearchThumb.shapeAppearanceModel = smallThumbShape
                    binding.tvSearchTitle.text = track.title
                    val statusBadge = when {
                        track.sourceType == com.example.data.model.AudioSourceType.LOCAL -> "LOCAL"
                        track.isCachedOffline -> "CACHED"
                        else -> null
                    }
                    binding.tvSearchSubtitle.text = listOfNotNull(
                        "${track.artist} · ${VeyraTimeFormatter.formatElapsed(track.durationMs)}",
                        statusBadge
                    ).joinToString(" · ")
                    TrackSourceIconHelper.bindLogo(binding.ivSearchSourceLogo, track)
                    binding.ivSearchThumb.load(track.parsedArtworkUri()) {
                        crossfade(180)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    binding.btnSearchAddQueue.visibility = View.VISIBLE
                    binding.btnSearchAddQueue.setImageResource(R.drawable.ic_add_queue)
                    binding.btnSearchAddQueue.contentDescription =
                        binding.root.context.getString(R.string.action_add_to_queue)
                    binding.root.setOnClickListener { onPlayTrackClicked(track) }
                    binding.btnSearchAddQueue.setOnClickListener { onAddTrackToQueueClicked(track) }
                }
                is CatalogSearchItem.Collection -> {
                    val collection = item.collection
                    binding.ivSearchThumb.shapeAppearanceModel = smallThumbShape
                    binding.tvSearchTitle.text = collection.title
                    binding.tvSearchSubtitle.text =
                        "${collection.kind.labelEs} · ${collection.subtitle}"
                    TrackSourceIconHelper.bindLogo(binding.ivSearchSourceLogo, null)
                    binding.ivSearchThumb.load(collection.artworkUri?.toUri()) {
                        crossfade(180)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    binding.btnSearchAddQueue.visibility = View.VISIBLE
                    binding.btnSearchAddQueue.setImageResource(R.drawable.ic_add_queue)
                    binding.btnSearchAddQueue.contentDescription =
                        binding.root.context.getString(R.string.action_add_to_queue)
                    binding.root.setOnClickListener { onOpenCollectionClicked(collection) }
                    binding.btnSearchAddQueue.setOnClickListener {
                        onAddCollectionToQueueClicked(collection)
                    }
                }
                is CatalogSearchItem.Artist -> {
                    val artist = item.artist
                    binding.ivSearchThumb.shapeAppearanceModel = circleShape
                    binding.tvSearchTitle.text = artist.name
                    binding.tvSearchSubtitle.text = artist.subtitle.ifBlank {
                        binding.root.context.getString(R.string.search_artist_card_subtitle)
                    }
                    TrackSourceIconHelper.bindLogo(binding.ivSearchSourceLogo, null)
                    binding.ivSearchThumb.load(artist.artworkUri?.toUri()) {
                        crossfade(180)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    // No "Ir a Perfil" or action button on artist cards — tapping anywhere on the card opens the profile
                    binding.btnSearchAddQueue.visibility = View.GONE
                    binding.btnSearchAddQueue.setOnClickListener(null)
                    binding.root.setOnClickListener { onOpenArtistClicked(artist) }
                }
                is CatalogSearchItem.SectionHeader -> Unit
            }
        }
    }

    private object SearchDiffCallback : DiffUtil.ItemCallback<CatalogSearchItem>() {
        override fun areItemsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: CatalogSearchItem, newItem: CatalogSearchItem): Boolean =
            oldItem == newItem
    }

    private companion object {
        const val VIEW_TYPE_ITEM = 0
        const val VIEW_TYPE_HEADER = 1
    }
}
