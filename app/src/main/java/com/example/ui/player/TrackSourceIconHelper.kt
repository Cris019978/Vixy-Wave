package com.example.ui.player

import android.view.View
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.example.R
import com.example.data.model.AudioSourceType
import com.example.data.model.Track

/**
 * Resolves the compact origin logo icon for each song row (Open Catalog vs YouTube)
 * displaying ONLY the brand logo without any redundant source-text suffix.
 */
object TrackSourceIconHelper {

    data class SourceLogo(
        @DrawableRes val iconRes: Int,
        @StringRes val contentDescriptionRes: Int
    )

    fun resolveOriginLogo(track: Track): SourceLogo? {
        if (track.sourceType == AudioSourceType.LOCAL) return null
        return when {
            track.isAudiusOrigin() -> SourceLogo(R.drawable.ic_source_audius, R.string.cd_source_audius)
            track.isOpenCatalogOrigin() -> SourceLogo(R.drawable.ic_source_open_catalog, R.string.cd_source_open_catalog)
            else -> SourceLogo(R.drawable.ic_source_youtube, R.string.cd_source_youtube)
        }
    }

    fun bindLogo(imageView: ImageView, track: Track?) {
        val logo = track?.let(::resolveOriginLogo)
        if (logo == null) {
            imageView.visibility = View.GONE
            imageView.setImageDrawable(null)
            imageView.contentDescription = null
        } else {
            imageView.visibility = View.VISIBLE
            imageView.setImageResource(logo.iconRes)
            imageView.contentDescription = imageView.context.getString(logo.contentDescriptionRes)
        }
    }
}
