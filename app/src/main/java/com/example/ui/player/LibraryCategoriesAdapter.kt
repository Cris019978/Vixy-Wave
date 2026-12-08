package com.example.ui.player

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.example.R
import com.example.databinding.ItemLibraryCategoryCardBinding
import com.example.theme.VeyraResolvedColors
import kotlin.math.max

data class LibraryCategoryUiItem(
    val id: LibraryCategoryId,
    val title: String,
    val countLabel: String,
    val previewArtworkUri: String?,
    @DrawableRes val iconRes: Int,
    val isEmpty: Boolean
)

class LibraryCategoriesAdapter(
    private val onCategoryClicked: (LibraryCategoryUiItem) -> Unit
) : ListAdapter<LibraryCategoryUiItem, LibraryCategoriesAdapter.CategoryViewHolder>(CategoryDiff) {

    @ColorInt private var cardSurfaceColor: Int = 0xFF18181A.toInt()
    @ColorInt private var cardStrokeColor: Int = 0x22FFFFFF
    @ColorInt private var badgeSurfaceColor: Int = 0xFF222226.toInt()
    @ColorInt private var accentColor: Int = 0xFFA32D44.toInt()
    @ColorInt private var primaryTextColor: Int = 0xFFF2F4F3.toInt()
    @ColorInt private var secondaryTextColor: Int = 0xFFB5B0AE.toInt()
    @ColorInt private var mutedTextColor: Int = 0xFF787270.toInt()
    private var isLightTheme: Boolean = false

    fun updateThemeColors(palette: VeyraResolvedColors) {
        if (cardSurfaceColor == palette.elevatedSurface &&
            cardStrokeColor == palette.hairline &&
            accentColor == palette.accent &&
            primaryTextColor == palette.textPrimary &&
            isLightTheme == palette.isLightTheme
        ) return
        cardSurfaceColor = palette.elevatedSurface
        cardStrokeColor = palette.hairline
        badgeSurfaceColor = palette.cardElevated
        accentColor = palette.accent
        primaryTextColor = palette.textPrimary
        secondaryTextColor = palette.textSecondary
        mutedTextColor = palette.textMuted
        isLightTheme = palette.isLightTheme
        if (itemCount > 0) notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CategoryViewHolder {
        val binding = ItemLibraryCategoryCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CategoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CategoryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class CategoryViewHolder(
        private val binding: ItemLibraryCategoryCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: LibraryCategoryUiItem) {
            val density = binding.root.resources.displayMetrics.density
            binding.libraryCategoryCardRoot.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(cardSurfaceColor)
                setStroke(max(1, (1f * density).toInt()), cardStrokeColor)
            }

            val iconTint = resolveCategoryTint(item.id)
            val badgeFill = ColorUtils.setAlphaComponent(
                iconTint,
                if (isLightTheme) 26 else 36
            )
            binding.libraryCategoryIconBadge.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 13f * density
                setColor(badgeFill)
            }
            binding.ivLibraryCategoryIcon.setImageResource(item.iconRes)
            binding.ivLibraryCategoryIcon.imageTintList = ColorStateList.valueOf(iconTint)

            val artUri = item.previewArtworkUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)
            if (artUri != null) {
                binding.ivLibraryCategoryPreview.visibility = View.VISIBLE
                binding.ivLibraryCategoryPreview.load(artUri) {
                    size(112, 112)
                    crossfade(160)
                    placeholder(R.drawable.artwork_vixy_placeholder_1796229770135)
                    error(R.drawable.artwork_vixy_placeholder_1796229770135)
                }
            } else {
                binding.ivLibraryCategoryPreview.visibility = View.GONE
                binding.ivLibraryCategoryPreview.setImageDrawable(null)
            }

            binding.tvLibraryCategoryName.text = item.title
            binding.tvLibraryCategoryName.setTextColor(primaryTextColor)
            binding.tvLibraryCategoryCount.text = item.countLabel
            binding.tvLibraryCategoryCount.setTextColor(
                if (item.isEmpty) mutedTextColor else secondaryTextColor
            )

            binding.libraryCategoryCardRoot.contentDescription = "${item.title}, ${item.countLabel}"
            binding.libraryCategoryCardRoot.setOnClickListener { onCategoryClicked(item) }
        }

        @ColorInt
        private fun resolveCategoryTint(id: LibraryCategoryId): Int {
            return when (id) {
                LibraryCategoryId.FAVORITES -> accentColor
                LibraryCategoryId.DOWNLOADS -> accentColor
                LibraryCategoryId.LOCAL,
                LibraryCategoryId.PLAYLISTS,
                LibraryCategoryId.RECENTS,
                LibraryCategoryId.ALBUMS -> primaryTextColor
            }
        }
    }

    private object CategoryDiff : DiffUtil.ItemCallback<LibraryCategoryUiItem>() {
        override fun areItemsTheSame(
            oldItem: LibraryCategoryUiItem,
            newItem: LibraryCategoryUiItem
        ): Boolean = oldItem.id == newItem.id

        override fun areContentsTheSame(
            oldItem: LibraryCategoryUiItem,
            newItem: LibraryCategoryUiItem
        ): Boolean = oldItem == newItem
    }
}
