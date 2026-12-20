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
    /** Popular across services (discovery design sections 1/6). */
    POPULAR,
    DISCOVERY_PROFILE,
    NATIVE_CHART,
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
    val book: Book?,
    val progressFraction: Float? = null,
    val isResume: Boolean = false,
    val reasonLabelRes: Int? = null,
    val seriesLabel: String? = null,
    /** Provider-scoped series identity for lanes that act per series (skip). */
    val seriesId: String? = null,
    val missingSeriesVolume: Int? = null,
    val providerRank: Int? = null,
    val chartMeasure: PopularRanking.Measure? = null,
    val possibleCopy: Boolean = false,
    val access: AccessKind? = null,
    val needsAccessCheck: Boolean = false,
    /**
     * A verified external offer (discovery design section 1, mixed mode):
     * exactly one of [book] / [externalListing] is set. External cards NEVER
     * carry a Book — they open the shared book view route.
     */
    val externalListing: org.readaloud.app.domain.model.ExternalListing? = null,
)

/**
 * The default Home shelf order (discovery design section 1): Continue
 * listening, For you (RECOMMENDED), Popular across services (POPULAR), then
 * the personal lanes. The settings screen reorders/hides from this list; an
 * empty saved order means "use this". Existing custom orders migrate
 * idempotently ([PopularShelfMigration]) — the default change never reorders
 * an order the listener has stored.
 */
val DEFAULT_SHELF_ORDER = listOf(
    ShelfType.CONTINUE_LISTENING,
    ShelfType.RECOMMENDED,
    ShelfType.POPULAR,
    ShelfType.CONTINUE_SERIES,
    ShelfType.RECENTLY_AVAILABLE,
    ShelfType.SAVED_SEARCH,
    ShelfType.EXPLORE_GENRES,
)

/**
 * The idempotent startup shelf migration (discovery design section 1): a
 * NONEMPTY stored order missing POPULAR gains it AFTER the RECOMMENDED entry
 * (appended when RECOMMENDED is absent). An EMPTY order stays empty — it
 * follows the new defaults without a write.
 */
object PopularShelfMigration {
    fun apply(stored: List<String>): List<String> {
        if (stored.isEmpty() || ShelfType.POPULAR.name in stored) return stored
        val recIndex = stored.indexOf(ShelfType.RECOMMENDED.name)
        return if (recIndex >= 0) {
            stored.toMutableList().apply { add(recIndex + 1, ShelfType.POPULAR.name) }
        } else {
            stored + ShelfType.POPULAR.name
        }
    }
}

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
    val profile: DiscoveryProfile? = null,
    val chartMeasure: PopularRanking.Measure? = null,
    val chartMarket: String? = null,
) {
    // Published measures are separate lists. Keep their destinations stable
    // even when another provider becomes available first on refresh.
    val key: String get() = when {
        type == ShelfType.POPULAR && chartMeasure != null -> "$type:${items.firstOrNull()?.book?.source}:$chartMeasure"
        chartMeasure != null -> "$type:$chartMarket:$chartMeasure"
        profile != null -> "$type:${profile.id}"
        savedSearchId != null -> "$type:$savedSearchId"
        else -> type.name
    }
}