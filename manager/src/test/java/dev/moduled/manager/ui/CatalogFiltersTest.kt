package dev.moduled.manager.ui

import org.junit.Assert.*
import org.junit.Test

class CatalogFiltersTest {
    private fun item(id: String, name: String, category: String, author: String, status: String = "listed",
                     date: String = "2026-12-01T12:00:00Z") = CatalogItemUi(
        id, name, "Description", emptyList(), false, summary = "Useful module", category = category,
        authorName = author, status = status, tags = listOf("special-tag"), updatedAt = date,
    )
    private val modules = listOf(
        item("dev.test.alpha", "Alpha", "interface", "Ada"),
        item("dev.test.beta", "Beta", "downloads", "Bob", date = "2026-12-04T12:00:00Z"),
        item("dev.test.gamma", "Gamma", "interface", "Bob", "archived"),
    )

    @Test fun combinesSearchAndFacetsWithContextualCounts() {
        val result = presentCatalog(modules, "Useful special-tag", CatalogFilters(author = "Bob", status = "listed"), CatalogSort.UPDATED)
        assertEquals(listOf("Beta"), result.items.map { it.name })
        assertEquals(1, result.categories.single { it.key == "downloads" }.count)
        assertEquals(0, result.categories.single { it.key == "interface" }.count)
        assertEquals(1, result.authors.single { it.key == "Ada" }.count)
        assertEquals(1, result.statuses.single { it.key == "archived" }.count)
        assertEquals(3, result.total)
    }

    @Test fun filtersMustMatchOneVariantAndDuplicatesAreCountedOnce() {
        val duplicate = item("dev.test.alpha", "Alternative Alpha", "downloads", "Bob")
        val candidates = modules + duplicate
        val mismatch = presentCatalog(candidates, "", CatalogFilters(category = "downloads", author = "Ada"), CatalogSort.UPDATED)
        assertTrue(mismatch.items.isEmpty())
        val all = presentCatalog(candidates, "", CatalogFilters(), CatalogSort.NAME_ASC)
        assertEquals(3, all.items.size)
        assertEquals(2, all.categories.single { it.key == "downloads" }.count)
        assertEquals(3, all.total)
    }

    @Test fun sortsIndependentlyAndKeepsStableOrderForMissingDates() {
        assertEquals(listOf("Beta", "Alpha", "Gamma"), presentCatalog(modules, "", CatalogFilters(), CatalogSort.UPDATED).items.map { it.name })
        assertEquals(listOf("Gamma", "Beta", "Alpha"), presentCatalog(modules, "", CatalogFilters(), CatalogSort.NAME_DESC).items.map { it.name })
        val undated = item("dev.test.old", "Aardvark", "region", "Bob", date = "invalid")
        assertEquals("Aardvark", presentCatalog(modules + undated, "", CatalogFilters(), CatalogSort.UPDATED).items.last().name)
        assertTrue(presentCatalog(modules, "nothing", CatalogFilters(), CatalogSort.NAME_ASC).items.isEmpty())
    }

    @Test fun normalizesCanonicalCategoriesAndKeepsLegacyEntriesVisible() {
        assertEquals("feed", CatalogCategories.key("Лента и поиск"))
        assertEquals("feed", CatalogCategories.key("Feed and search"))
        assertEquals("interface", CatalogCategories.key(" INTERFACE "))
        assertEquals("other", CatalogCategories.key(""))
        assertEquals("custom", CatalogCategories.key("Custom"))
    }
}
