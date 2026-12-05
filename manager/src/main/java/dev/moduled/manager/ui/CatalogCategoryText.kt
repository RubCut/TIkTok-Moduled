package dev.moduled.manager.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.moduled.manager.R

/** Localize built-in facets while preserving third-party category IDs. */
@Composable
internal fun catalogCategoryLabel(key: String): String = when (key) {
    "interface" -> stringResource(R.string.catalog_category_interface)
    "feed" -> stringResource(R.string.catalog_category_feed)
    "downloads" -> stringResource(R.string.catalog_category_downloads)
    "region" -> stringResource(R.string.catalog_category_region)
    "publishing" -> stringResource(R.string.catalog_category_publishing)
    "other" -> stringResource(R.string.catalog_category_other)
    else -> key
}
