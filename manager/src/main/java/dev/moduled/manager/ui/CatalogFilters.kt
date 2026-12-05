package dev.moduled.manager.ui

import dev.moduled.core.CatalogIndex
import java.time.Instant
import java.util.Locale

enum class CatalogSort { UPDATED, NAME_ASC, NAME_DESC }

data class CatalogFilters(
    val category: String = "",
    val author: String = "",
    val status: String = "",
)

data class CatalogFacet(val key: String, val label: String, val count: Int)

internal object CatalogCategories {
    val labels = linkedMapOf(
        "interface" to "Interface", "feed" to "Feed and search", "downloads" to "Downloads",
        "region" to "Region", "publishing" to "Publishing",
    )
    private val aliases = mapOf(
        "интерфейс" to "interface", "лента и поиск" to "feed", "feed and search" to "feed",
        "загрузки" to "downloads", "регион" to "region", "публикации" to "publishing",
        "інтерфейс" to "interface", "стрічка й пошук" to "feed",
        "завантаження" to "downloads", "регіон" to "region", "публікації" to "publishing",
    )

    fun key(type: String, registry: List<CatalogIndex.Category> = emptyList()): String {
        val normalized = type.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return "other"
        if (labels.containsKey(normalized)) return normalized
        aliases[normalized]?.let { return it }
        return registry.firstOrNull { category ->
            (listOf(category.id, category.label) + category.aliases).any { it.equals(type.trim(), ignoreCase = true) }
        }?.id ?: normalized
    }

    fun label(key: String): String = labels[key] ?: if (key == "other") "Other" else key

    fun searchTerms(key: String): String = aliases.filterValues { it == key }.keys.joinToString(" ")
}

internal data class CatalogPresentation(
    val items: List<CatalogItemUi>,
    val categories: List<CatalogFacet>,
    val authors: List<CatalogFacet>,
    val statuses: List<CatalogFacet>,
    val total: Int,
)

/** Facets count module IDs. All selected dimensions must match the same source entry. */
internal fun presentCatalog(
    candidates: List<CatalogItemUi>,
    query: String,
    filters: CatalogFilters,
    sort: CatalogSort,
): CatalogPresentation {
    val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
    fun matches(item: CatalogItemUi, selected: CatalogFilters): Boolean {
        val text = (listOf(item.id, item.name, item.description, item.summary, item.authorName,
            item.category, CatalogCategories.label(item.category), CatalogCategories.searchTerms(item.category)) + item.tags).joinToString(" ").lowercase(Locale.ROOT)
        return words.all(text::contains) &&
            (selected.category.isEmpty() || selected.category == item.category) &&
            (selected.author.isEmpty() || selected.author == item.authorName) &&
            (selected.status.isEmpty() || selected.status == item.status)
    }
    fun facets(keys: List<String>, without: CatalogFilters, value: (CatalogItemUi) -> String,
               label: (String) -> String = { it }): List<CatalogFacet> {
        val counts = candidates.filter { matches(it, without) }.groupBy(value)
            .mapValues { (_, entries) -> entries.map { it.id }.distinct().size }
        return keys.distinct().filter { it.isNotEmpty() }.map { CatalogFacet(it, label(it), counts[it] ?: 0) }
    }
    val grouped = candidates.groupBy { it.id }
    val matching = grouped.values.mapNotNull { variants ->
        variants.firstOrNull { matches(it, filters) }?.copy(sources = variants.flatMap { it.sources })
    }
    val byName = compareBy<CatalogItemUi> { it.name.lowercase(Locale.ROOT) }.thenBy { it.id }
    val order = when (sort) {
        CatalogSort.NAME_ASC -> byName
        CatalogSort.NAME_DESC -> byName.reversed()
        CatalogSort.UPDATED -> compareByDescending<CatalogItemUi> {
            try { Instant.parse(it.updatedAt).toEpochMilli() } catch (_: Exception) { Long.MIN_VALUE }
        }.then(byName)
    }
    return CatalogPresentation(
        items = matching.sortedWith(order),
        categories = facets(CatalogCategories.labels.keys.toList() + candidates.map { it.category },
            filters.copy(category = ""), { it.category }, CatalogCategories::label),
        authors = facets((candidates.map { it.authorName } + filters.author).sortedBy { it.lowercase(Locale.ROOT) },
            filters.copy(author = ""), { it.authorName }),
        statuses = facets((candidates.map { it.status } + filters.status).sorted(),
            filters.copy(status = ""), { it.status }),
        total = grouped.size,
    )
}
