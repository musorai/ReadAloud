// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.domain.model

enum class ListeningCategory(val sources: List<BookSource>) {
    DOWNLOADS(BookSource.entries),
    LIBRARY(listOf(BookSource.ABS_SERVER)),
    FREE(DiscoveryAccess.STRUCTURAL_FULL.toList()),
    SUBSCRIPTIONS(listOf(BookSource.YANDEX_BOOKS)),
    PURCHASES(listOf(BookSource.LIBRO_FM, BookSource.LITRES)),
}

data class SourcePriority(
    val categories: List<ListeningCategory> = ListeningCategory.entries,
    val providers: Map<ListeningCategory, List<BookSource>> = emptyMap(),
) {
    fun providersIn(category: ListeningCategory): PrioritySources =
        PrioritySources(providers[category] ?: category.sources)

    /** A missing provider sorts after every explicitly ranked provider, never first via -1. */
    class PrioritySources internal constructor(
        private val sources: List<BookSource>,
    ) : AbstractList<BookSource>() {
        override val size: Int get() = sources.size
        override fun get(index: Int): BookSource = sources[index]

        override fun indexOf(source: BookSource): Int =
            sources.indexOf(source).let { if (it < 0) Int.MAX_VALUE else it }
    }

    fun move(category: ListeningCategory, source: BookSource?, by: Int): SourcePriority =
        if (source == null) {
            copy(categories = categories.move(category, by))
        } else {
            copy(providers = providers + (category to providersIn(category).move(source, by)))
        }

    private fun <T> List<T>.move(item: T, by: Int): List<T> {
        val from = indexOf(item)
        if (from !in indices) return this
        val to = (from + by.coerceIn(-size, size)).coerceIn(indices)
        if (from == to) return this
        return toMutableList().apply { add(to, removeAt(from)) }
    }
}
