package org.readaloud.app.domain.model

/**
 * Provider-catalog genre vocabularies (product doc section 4). These are the
 * genres the provider's own browse/search actually filters on; the Explore
 * Genres lane and the search chip bar both read from here, so a chip never
 * offers a filter the source cannot honour.
 */
object CatalogGenres {

    /**
     * LibriVox verified genres (English labels, as the catalogue lists them).
     * Kept in sync with the search chip bar; scraped from the LibriVox
     * catalogue on 2026-12-05.
     */
    /**
     * akniga.org sections (slug -> display label). Labels are the site's own
     * Russian names - shown in the original language, not translated. Scraped
     * from https://akniga.org/sections/ on 2026-12-05; section pages use the
     * same card structure as search with pagination at /section/{slug}/pageN/.
     */
    val AKNINGA_SECTIONS: List<Pair<String, String>> = listOf(
        "fantasy" to "Фантастика, фэнтези",
        "detective" to "Детективы, триллеры",
        "roman" to "Роман, проза",
        "uzhasy_mistika" to "Ужасы, мистика",
        "classic" to "Классика",
        "psihologiya" to "Психология, философия",
        "audiospektakli" to "Аудиоспектакли",
        "priklucheniya" to "Приключения",
        "istoriya" to "История",
        "ranobe" to "Ранобэ, новеллы",
        "nauchno_populyarnye" to "Научно-популярное",
        "humor" to "Юмор, сатира",
        "spirituality" to "Эзотерика",
        "business" to "Бизнес",
        "obuchenie" to "Обучение",
        "detskie" to "Аудиосказки и рассказы для детей",
        "biography" to "Биографии, мемуары",
        "raznoe" to "Разное",
        "health" to "Медицина, здоровье",
        "inostrannie" to "На иностранных языках",
        "religion" to "Религия",
        "travel" to "Путешествия",
        "poeziya" to "Поэзия",
        "skazki" to "Сказки",
    )

    val LIBRIVOX_VERIFIED: List<String> = listOf(
        "Drama", "Romance", "Science", "Poetry", "History", "Comedy",
        "Literary Fiction", "Biography", "Science Fiction", "Philosophy",
        "Religion", "Satire",
    )
}
