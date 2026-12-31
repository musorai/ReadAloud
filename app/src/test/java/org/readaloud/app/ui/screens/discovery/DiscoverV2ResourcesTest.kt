// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import java.lang.reflect.Modifier
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node

class DiscoverV2ResourcesTest {
    private val resDir = listOf("src/main/res", "app/src/main/res")
        .map { java.io.File(it) }
        .first { it.exists() }
    private val englishFile = resDir.resolve("values/strings.xml")
    private val russianFile = resDir.resolve("values-ru/strings.xml")
    private val placeholderRegex = Regex("%[0-9]+\\$[ds]")

    private val expectedStringKeys = setOf(
        "discover_v2_apple_mosaic_title",
        "discover_v2_audible_mosaic_title",
        "discover_v2_book1_badge",
        "discover_v2_book_rating_short",
        "discover_v2_charts_glance_title",
        "discover_v2_collection_unknown",
        "discover_v2_collections_title",
        "discover_v2_combined_explain_1",
        "discover_v2_combined_explain_2",
        "discover_v2_combined_explain_3",
        "discover_v2_directory",
        "discover_v2_drama_comedy",
        "discover_v2_drama_sub",
        "discover_v2_empty_source_page",
        "discover_v2_external_book_page",
        "discover_v2_follow_cold_title",
        "discover_v2_follows_title",
        "discover_v2_free_on_librivox",
        "discover_v2_from_interests_eyebrow",
        "discover_v2_genre_spotlight_eyebrow",
        "discover_v2_how_combined",
        "discover_v2_in_library",
        "discover_v2_intent_title",
        "discover_v2_kicker_apple",
        "discover_v2_kicker_audible",
        "discover_v2_kicker_open",
        "discover_v2_known_runtimes",
        "discover_v2_library_sub",
        "discover_v2_linkout_tag",
        "discover_v2_litres_tab",
        "discover_v2_native_order_sub",
        "discover_v2_no_release_feed",
        "discover_v2_open_catalogues",
        "discover_v2_open_follows",
        "discover_v2_open_in_browser",
        "discover_v2_people_find",
        "discover_v2_people_title",
        "discover_v2_personalize",
        "discover_v2_pick_genres_strip",
        "discover_v2_role_author",
        "discover_v2_role_narrator",
        "discover_v2_runtime_hm",
        "discover_v2_runtime_m",
        "discover_v2_series_starters_title",
        "discover_v2_series_sub",
        "discover_v2_under_2h",
    )
    private val expectedPluralKeys = setOf(
        "discover_v2_collection_footer_count",
        "discover_v2_combined_sources_count",
        "discover_v2_combined_work_sources_count",
        "discover_v2_people_titles_count",
    )

    private fun resources(file: java.io.File): List<Element> {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = document.documentElement
        return (0 until root.childNodes.length)
            .map { root.childNodes.item(it) }
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { it as Element }
            .filter { it.tagName == "string" || it.tagName == "plurals" }
    }

    private fun directItems(element: Element): List<Element> =
        (0 until element.childNodes.length)
            .map { element.childNodes.item(it) }
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { it as Element }
            .filter { it.tagName == "item" }

    private fun placeholders(element: Element): Set<String> =
        placeholderRegex.findAll(element.textContent).map { it.value }.toSet()

    private fun pluralPlaceholders(plural: Element): Set<String> =
        directItems(plural).flatMap { placeholders(it) }.toSet()

    @Test
    fun discoverV2KeysMatchAcrossLocales() {
        val english = resources(englishFile)
            .filter { it.getAttribute("name").startsWith("discover_v2_") }
            .associate { it.getAttribute("name") to it.tagName }
        val russian = resources(russianFile)
            .filter { it.getAttribute("name").startsWith("discover_v2_") }
            .associate { it.getAttribute("name") to it.tagName }

        assertEquals("Discover v2 keys must form a locale bijection", english.keys, russian.keys)
        english.forEach { (key, tag) ->
            assertEquals("Resource type differs for $key", tag, russian[key])
        }
    }

    @Test
    fun stringAndPluralNamesAreUnique() {
        mapOf("EN" to englishFile, "RU" to russianFile).forEach { (locale, file) ->
            val names = resources(file).map { it.getAttribute("name") }
            assertEquals(
                "$locale contains duplicate string or plurals names: ${names.groupBy { it }.filterValues { it.size > 1 }.keys}",
                names.distinct().size,
                names.size,
            )
        }
    }

    @Test
    fun pluralAndStringPlaceholdersMatch() {
        val englishPlurals = resources(englishFile)
            .filter { it.tagName == "plurals" }
            .associateBy { it.getAttribute("name") }
        val russianPlurals = resources(russianFile)
            .filter { it.tagName == "plurals" }
            .associateBy { it.getAttribute("name") }

        mapOf("EN" to englishPlurals, "RU" to russianPlurals).forEach { (locale, plurals) ->
            plurals.forEach { (name, plural) ->
                val items = directItems(plural)
                assertTrue(
                    "$locale plural $name must contain quantity=other",
                    items.any { it.getAttribute("quantity") == "other" },
                )
                val commonPlaceholders = pluralPlaceholders(plural)
                items.forEach { item ->
                    assertEquals(
                        "$locale plural $name has inconsistent placeholders in quantity=${item.getAttribute("quantity")}",
                        commonPlaceholders,
                        placeholders(item),
                    )
                }
            }
        }
        assertEquals("Plural keys differ between locales", englishPlurals.keys, russianPlurals.keys)
        englishPlurals.forEach { (name, plural) ->
            val russian = russianPlurals[name]
            assertNotNull("Missing RU plural $name", russian)
            assertEquals(
                "Plural placeholders differ for $name",
                pluralPlaceholders(plural),
                pluralPlaceholders(russian!!),
            )
        }

        val englishStrings = resources(englishFile)
            .filter { it.tagName == "string" && it.getAttribute("name").startsWith("discover_v2_") }
            .associateBy { it.getAttribute("name") }
        val russianStrings = resources(russianFile)
            .filter { it.tagName == "string" && it.getAttribute("name").startsWith("discover_v2_") }
            .associateBy { it.getAttribute("name") }
        assertEquals(englishStrings.keys, russianStrings.keys)
        englishStrings.forEach { (name, string) ->
            val russian = russianStrings[name]
            assertNotNull("Missing RU string $name", russian)
            assertEquals(
                "String placeholders differ for $name",
                placeholders(string),
                placeholders(russian!!),
            )
        }
    }

    @Test
    fun allSpecifiedDiscoverV2KeysExist() {
        assertEquals(46, expectedStringKeys.size)
        assertEquals(4, expectedPluralKeys.size)
        val expectedKeys = expectedStringKeys + expectedPluralKeys
        assertEquals(50, expectedKeys.size)

        mapOf("EN" to englishFile, "RU" to russianFile).forEach { (locale, file) ->
            val entries = resources(file).associate { it.getAttribute("name") to it.tagName }
            expectedStringKeys.forEach { key ->
                assertEquals("$locale is missing string $key", "string", entries[key])
            }
            expectedPluralKeys.forEach { key ->
                assertEquals("$locale is missing plurals $key", "plurals", entries[key])
            }
        }
    }

    @Test
    fun bookRatingShortDoesNotCollideWithRatingWorkScope() {
        mapOf("EN" to englishFile, "RU" to russianFile).forEach { (locale, file) ->
            val stringsMap = resources(file)
                .filter { it.tagName == "string" }
                .associate { it.getAttribute("name") to it.textContent }
            assertNotEquals(
                "$locale short book-rating tag collides with rating_work_scope",
                stringsMap["discover_v2_book_rating_short"],
                stringsMap["rating_work_scope"],
            )
        }
    }

    @Test
    fun tagsArePrefixedUniqueAndStable() {
        val fields = DiscoverV2Tags::class.java.declaredFields.filter {
            Modifier.isStatic(it.modifiers) && it.type == String::class.java
        }
        assertEquals(31, fields.size)
        val values = fields.map { it.get(null) as String }
        assertTrue(values.all { it.startsWith("discoverV2.") })
        assertEquals("Discover v2 tag values must be unique", values.distinct().size, values.size)

        assertEquals("discoverV2.list", DiscoverV2Tags.LIST)
        assertEquals(
            "discoverV2.newReleaseOption.LIBRIVOX",
            DiscoverV2Tags.newReleaseOption("LIBRIVOX"),
        )
        assertEquals("discoverV2.newReleaseOption.all", DiscoverV2Tags.newReleaseOption("all"))
        listOf(
            DiscoverV2Tags.intentTile("under2h"),
            DiscoverV2Tags.mosaic("apple"),
            DiscoverV2Tags.chartsTab("apple"),
            DiscoverV2Tags.cardTag("m", "k"),
        ).forEach { tag ->
            assertTrue(tag.startsWith("discoverV2."))
        }
    }
}
