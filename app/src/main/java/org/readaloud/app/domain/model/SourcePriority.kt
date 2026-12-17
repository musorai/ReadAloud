package org.readaloud.app.domain.model

enum class ListeningCategory(val sources: List<BookSource>) {
    DOWNLOADS(BookSource.entries),
    LIBRARY(listOf(BookSource.ABS_SERVER)),
    FREE(listOf(BookSource.LIBRIVOX, BookSource.INTERNET_ARCHIVE, BookSource.AKNINGA, BookSource.KNIGAVUHE)),
    SUBSCRIPTIONS(listOf(BookSource.YANDEX_BOOKS)),
    PURCHASES(listOf(BookSource.LIBRO_FM, BookSource.LITRES)),
}

data class SourcePriority(
    val categories: List<ListeningCategory> = ListeningCategory.entries,
    val providers: Map<ListeningCategory, List<BookSource>> = emptyMap(),
) {
    fun providersIn(category: ListeningCategory): List<BookSource> =
        providers[category] ?: category.sources

    fun move(category: ListeningCategory, source: BookSource?, by: Int): SourcePriority =
        if (source == null) {
            copy(categories = categories.move(category, by))
        } else {
            copy(providers = providers + (category to providersIn(category).move(source, by)))
        }

    private fun <T> List<T>.move(item: T, by: Int): List<T> {
        val from = indexOf(item)
        if (from < 0) return this
        val to = (from + by.coerceIn(-size, size)).coerceIn(indices)
        if (from == to) return this
        return toMutableList().apply { add(to, removeAt(from)) }
    }
}
