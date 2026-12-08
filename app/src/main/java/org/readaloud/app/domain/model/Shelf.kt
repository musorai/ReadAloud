package org.readaloud.app.domain.model

/**
 * A Home shelf (lane) in the shelf-based Home redesign (product doc section 3,
 * plan Phase 11). All audiobook shelves share one cover-first book card; the
 * shelf carries only the data the card needs, and per-lane state so one failed
 * remote lane never hides personal lanes.
 */
enum class ShelfType {
    CONTINUE_LISTENING,
    CONTINUE_SERIES,
    NEW_FROM_FAVOURITES,
    RECOMMENDED,
    NEW_IN_FAVOURITE_GENRES,
    RECENTLY_AVAILABLE,
    EXPLORE_GENRES,
    SAVED_SEARCH,
    ;

    /** Stable string-resource key for the lane title; resolved in the UI. */
    val titleKey: String get() = "shelf.${name.lowercase()}"
}

enum class ShelfState { LOADING, SUCCESS, EMPTY, ERROR }

/**
 * One card in a shelf. A [Book] plus optional shelf-specific decoration:
 * progress (Continue Listening), an explicit resume flag, a recommendation
 * reason, or a series sequence label. Decorations are additive; the base card
 * is shared with non-personal shelves. The recommendation reason arrives as
 * a string-resource id (F7.10 review): the domain stays context-free and the
 * UI resolves the localized label.
 */
data class ShelfItem(
    val book: Book,
    val progressFraction: Float? = null,
    val isResume: Boolean = false,
    val reasonLabelRes: Int? = null,
    val seriesLabel: String? = null,
    /** Provider-scoped series identity for lanes that act per series (skip). */
    val seriesId: String? = null,
)

/**
 * The default Home shelf order (plan Phase 15 note): personal history first,
 * then discovery, then the listener's own saved searches. The settings screen
 * reorders/hides from this list; an empty saved order means "use this".
 */
val DEFAULT_SHELF_ORDER = listOf(
    ShelfType.CONTINUE_LISTENING,
    ShelfType.CONTINUE_SERIES,
    ShelfType.RECENTLY_AVAILABLE,
    ShelfType.RECOMMENDED,
    ShelfType.SAVED_SEARCH,
    ShelfType.EXPLORE_GENRES,
)

/**
 * A rendered lane. [seeAllTitleKey] non-null means a larger list can be opened;
 * null hides "See all" (product doc section 3.4). [savedSearchId] is set for
 * SAVED_SEARCH shelves so the lane can rerun its query.
 */
data class Shelf(
    val type: ShelfType,
    val items: List<ShelfItem>,
    val state: ShelfState = ShelfState.LOADING,
    val seeAll: Boolean = false,
    val savedSearchId: String? = null,
    /** Dynamic lane title (saved-search names); null falls back to the type label. */
    val titleOverride: String? = null,
) {
    val key: String get() = if (savedSearchId != null) "$type:$savedSearchId" else type.name
}