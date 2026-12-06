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
import com.example.data.model.Track
import com.example.data.model.UserPlaylist
import com.example.databinding.ItemLibraryGroupBinding
import com.example.databinding.ItemNotificationCardBinding
import com.example.databinding.ItemPlaylistListRowBinding
import com.example.databinding.ItemRecentSearchBinding
import com.example.theme.VeyraResolvedColors
import kotlin.math.max

class RecentSearchesAdapter(
    private val onQueryClicked: (String) -> Unit,
    private val onRemoveClicked: (String) -> Unit
) : ListAdapter<String, RecentSearchesAdapter.RecentViewHolder>(StringDiff) {

    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()
    @ColorInt private var mutedTextColor: Int = 0xFF72767C.toInt()

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary &&
            secondaryTextColor == palette.textSecondary &&
            mutedTextColor == palette.textMuted
        ) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        mutedTextColor = palette.textMuted
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecentViewHolder {
        val binding = ItemRecentSearchBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return RecentViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RecentViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RecentViewHolder(
        private val binding: ItemRecentSearchBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(query: String) {
            binding.tvRecentQuery.text = query
            binding.tvRecentQuery.setTextColor(primaryTextColor)
            binding.ivRecentIcon.imageTintList = ColorStateList.valueOf(secondaryTextColor)
            binding.btnRemoveRecent.imageTintList = ColorStateList.valueOf(mutedTextColor)
            binding.root.setOnClickListener { onQueryClicked(query) }
            binding.btnRemoveRecent.setOnClickListener { onRemoveClicked(query) }
        }
    }

    private object StringDiff : DiffUtil.ItemCallback<String>() {
        override fun areItemsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
        override fun areContentsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
    }
}

class NotificationsAdapter(
    private val onActionClicked: (VixyNotificationItem) -> Unit
) : ListAdapter<VixyNotificationItem, NotificationsAdapter.NotifViewHolder>(NotifDiff) {

    @ColorInt private var cardSurfaceColor: Int = 0xFF18181A.toInt()
    @ColorInt private var cardStrokeColor: Int = 0x22FFFFFF
    @ColorInt private var badgeFillColor: Int = 0xFF222226.toInt()
    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (cardSurfaceColor == palette.elevatedSurface &&
            cardStrokeColor == palette.hairline &&
            primaryTextColor == palette.textPrimary
        ) return
        cardSurfaceColor = palette.elevatedSurface
        cardStrokeColor = palette.hairline
        badgeFillColor = palette.cardElevated
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): NotifViewHolder {
        val binding = ItemNotificationCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return NotifViewHolder(binding)
    }

    override fun onBindViewHolder(holder: NotifViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class NotifViewHolder(
        private val binding: ItemNotificationCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: VixyNotificationItem) {
            val density = binding.root.resources.displayMetrics.density
            binding.notificationCardRoot.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(cardSurfaceColor)
                setStroke(max(1, (1f * density).toInt()), cardStrokeColor)
            }
            binding.badgeNotificationIcon.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(badgeFillColor)
            }

            binding.tvNotificationMeta.text = formatRelativeMeta(item.timestampMs)
            binding.tvNotificationMeta.setTextColor(secondaryTextColor)
            binding.tvNotificationTitle.text = item.title
            binding.tvNotificationTitle.setTextColor(primaryTextColor)
            binding.tvNotificationBody.text = item.message
            binding.tvNotificationBody.setTextColor(secondaryTextColor)

            val typeIconRes = when (item.kind) {
                VixyNotificationKind.PLAYBACK -> R.drawable.ic_vixy_bars
                VixyNotificationKind.DOWNLOAD_COMPLETE -> R.drawable.ic_download
                VixyNotificationKind.LIBRARY_SCAN -> R.drawable.ic_music_note
                VixyNotificationKind.PLAYLIST_CREATED -> R.drawable.ic_playlist_list
            }
            binding.ivNotificationTypeIcon.setImageResource(typeIconRes)
            binding.ivNotificationTypeIcon.imageTintList = ColorStateList.valueOf(primaryTextColor)

            val actionIconRes = when (item.kind) {
                VixyNotificationKind.PLAYBACK -> R.drawable.ic_play
                VixyNotificationKind.DOWNLOAD_COMPLETE,
                VixyNotificationKind.LIBRARY_SCAN -> R.drawable.ic_check
                VixyNotificationKind.PLAYLIST_CREATED -> R.drawable.ic_chevron_right
            }
            binding.btnNotificationAction.setImageResource(actionIconRes)
            binding.btnNotificationAction.imageTintList = ColorStateList.valueOf(primaryTextColor)

            binding.notificationCardRoot.setOnClickListener { onActionClicked(item) }
            binding.btnNotificationAction.setOnClickListener { onActionClicked(item) }
        }

        private fun formatRelativeMeta(timestampMs: Long): String {
            val diffMin = ((System.currentTimeMillis() - timestampMs).coerceAtLeast(0L) / 60_000L).toInt()
            return when {
                diffMin < 1 -> "Vixy · Ahora"
                diffMin < 60 -> "Vixy · Hace $diffMin min"
                else -> "Vixy · Hace ${diffMin / 60} h"
            }
        }
    }

    private object NotifDiff : DiffUtil.ItemCallback<VixyNotificationItem>() {
        override fun areItemsTheSame(oldItem: VixyNotificationItem, newItem: VixyNotificationItem): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: VixyNotificationItem, newItem: VixyNotificationItem): Boolean =
            oldItem == newItem
    }
}

data class LibraryGroupUiItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val artworkUri: String?,
    val tracks: List<Track>
)

class LibraryGroupsAdapter(
    private val onGroupClicked: (LibraryGroupUiItem) -> Unit
) : ListAdapter<LibraryGroupUiItem, LibraryGroupsAdapter.GroupViewHolder>(GroupDiff) {

    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (primaryTextColor == palette.textPrimary && secondaryTextColor == palette.textSecondary) return
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val binding = ItemLibraryGroupBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return GroupViewHolder(binding)
    }

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class GroupViewHolder(
        private val binding: ItemLibraryGroupBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: LibraryGroupUiItem) {
            binding.tvGroupTitle.text = item.title
            binding.tvGroupTitle.setTextColor(primaryTextColor)
            binding.tvGroupSubtitle.text = item.subtitle
            binding.tvGroupSubtitle.setTextColor(secondaryTextColor)
            binding.ivGroupChevron.imageTintList = ColorStateList.valueOf(secondaryTextColor)

            val artUri = item.artworkUri ?: item.tracks.firstOrNull { !it.artworkUri.isNullOrBlank() }?.parsedArtworkUri()
            binding.ivGroupArtwork.load(artUri) {
                size(128, 128)
                crossfade(160)
                placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                error(R.drawable.artwork_vixy_placeholder_1796229770135)
            }
            binding.root.setOnClickListener { onGroupClicked(item) }
        }
    }

    private object GroupDiff : DiffUtil.ItemCallback<LibraryGroupUiItem>() {
        override fun areItemsTheSame(oldItem: LibraryGroupUiItem, newItem: LibraryGroupUiItem): Boolean =
            oldItem.key == newItem.key

        override fun areContentsTheSame(oldItem: LibraryGroupUiItem, newItem: LibraryGroupUiItem): Boolean =
            oldItem == newItem
    }
}

sealed interface PlaylistRowUiItem {
    val stableId: String

    data class SmartRow(
        override val stableId: String,
        val title: String,
        val subtitle: String,
        val isFavorites: Boolean,
        val tracks: List<Track>
    ) : PlaylistRowUiItem

    data class UserRow(
        val playlist: UserPlaylist,
        val subtitle: String
    ) : PlaylistRowUiItem {
        override val stableId: String = "user_${playlist.id}"
    }
}

class PlaylistListRowsAdapter(
    private val onRowClicked: (PlaylistRowUiItem) -> Unit,
    private val onUserMoreClicked: (View, UserPlaylist) -> Unit
) : ListAdapter<PlaylistRowUiItem, PlaylistListRowsAdapter.PlaylistRowViewHolder>(RowDiff) {

    @ColorInt private var cardSurfaceColor: Int = 0xFF18181A.toInt()
    @ColorInt private var cardStrokeColor: Int = 0x22FFFFFF
    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFA6A9AC.toInt()

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (cardSurfaceColor == palette.elevatedSurface &&
            cardStrokeColor == palette.hairline &&
            primaryTextColor == palette.textPrimary
        ) return
        cardSurfaceColor = palette.elevatedSurface
        cardStrokeColor = palette.hairline
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistRowViewHolder {
        val binding = ItemPlaylistListRowBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return PlaylistRowViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PlaylistRowViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class PlaylistRowViewHolder(
        private val binding: ItemPlaylistListRowBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: PlaylistRowUiItem) {
            val density = binding.root.resources.displayMetrics.density
            binding.playlistRowIconBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(cardSurfaceColor)
                setStroke(max(1, (1f * density).toInt()), cardStrokeColor)
            }

            when (item) {
                is PlaylistRowUiItem.SmartRow -> {
                    binding.tvPlaylistRowTitle.text = item.title
                    binding.tvPlaylistRowSubtitle.text = item.subtitle
                    binding.playlistRowIconBadge.visibility = View.VISIBLE
                    binding.ivPlaylistRowSmartIcon.setImageResource(
                        if (item.isFavorites) R.drawable.ic_star_filled else R.drawable.ic_download
                    )
                    binding.ivPlaylistRowSmartIcon.imageTintList = ColorStateList.valueOf(primaryTextColor)
                    binding.btnPlaylistRowMore.visibility = View.GONE
                }
                is PlaylistRowUiItem.UserRow -> {
                    binding.tvPlaylistRowTitle.text = item.playlist.name
                    binding.tvPlaylistRowSubtitle.text = item.subtitle
                    binding.playlistRowIconBadge.visibility = View.GONE
                    binding.ivPlaylistRowArtwork.load(item.playlist.artworkUri) {
                        size(144, 144)
                        crossfade(160)
                        placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                        error(R.drawable.artwork_vixy_placeholder_1796229770135)
                    }
                    binding.btnPlaylistRowMore.visibility = View.VISIBLE
                    binding.btnPlaylistRowMore.setOnClickListener { anchor ->
                        onUserMoreClicked(anchor, item.playlist)
                    }
                }
            }
            binding.tvPlaylistRowTitle.setTextColor(primaryTextColor)
            binding.tvPlaylistRowSubtitle.setTextColor(secondaryTextColor)
            binding.btnPlaylistRowMore.imageTintList = ColorStateList.valueOf(secondaryTextColor)
            binding.playlistRowRoot.setOnClickListener { onRowClicked(item) }
        }
    }

    private object RowDiff : DiffUtil.ItemCallback<PlaylistRowUiItem>() {
        override fun areItemsTheSame(oldItem: PlaylistRowUiItem, newItem: PlaylistRowUiItem): Boolean =
            oldItem.stableId == newItem.stableId

        override fun areContentsTheSame(oldItem: PlaylistRowUiItem, newItem: PlaylistRowUiItem): Boolean =
            oldItem == newItem
    }
}
