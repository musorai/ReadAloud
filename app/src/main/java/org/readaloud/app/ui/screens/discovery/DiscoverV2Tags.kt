// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

object DiscoverV2Tags {
    const val LIST = "discoverV2.list"

    const val MODULE_BROWSE_BY = "discoverV2.module.browseBy"
    const val MODULE_INTENT = "discoverV2.module.intent"
    const val MODULE_GENRE = "discoverV2.module.genre"
    const val MODULE_MOSAICS = "discoverV2.module.mosaics"
    const val MODULE_SERIES = "discoverV2.module.series"
    const val MODULE_CHARTS_GLANCE = "discoverV2.module.chartsGlance"
    const val MODULE_PEOPLE = "discoverV2.module.people"
    const val MODULE_NEW_RELEASES = "discoverV2.module.newReleases"
    const val MODULE_FOLLOWS = "discoverV2.module.follows"

    const val SEE_ALL_GENRE = "discoverV2.seeAll.genre"
    const val SEE_ALL_SERIES = "discoverV2.seeAll.series"
    const val SEE_ALL_CHARTS_GLANCE = "discoverV2.seeAll.chartsGlance"
    const val SEE_ALL_NEW_RELEASES = "discoverV2.seeAll.newReleases"
    const val SEE_ALL_FOLLOWS = "discoverV2.seeAll.follows"

    const val PERSONALIZE_GENRE = "discoverV2.genre.personalize"
    const val INTEREST_GENRE_DROPDOWN = "discoverV2.genre.dropdown"
    const val PEOPLE_DIRECTORY = "discoverV2.people.directory"
    const val CHARTS_GLANCE_CARD = "discoverV2.chartsGlance.card"
    const val FOLLOW_COLD_CARD = "discoverV2.follow.coldCard"
    const val FOLLOW_OPEN = "discoverV2.follow.open"
    const val COLLECTION_ROOT = "discoverV2.collection.root"

    const val NEW_RELEASE_SOURCE_PILL = "discoverV2.newReleases.sourcePill"
    const val NEW_RELEASES_MENU = "discoverV2.newReleases.menu"
    const val NEW_RELEASE_MANAGE = "discoverV2.newReleases.manage"
    const val NEW_RELEASE_MANAGE_ACTION = "discoverV2.newReleases.manageAction"

    const val RATINGS_CARD = "discoverV2.ratings.card"
    const val RATINGS_COMBINED_SUMMARY = "discoverV2.ratings.combined"
    const val RATINGS_HOW = "discoverV2.ratings.how"
    const val RATINGS_HOW_BOX = "discoverV2.ratings.howBox"
    const val RATINGS_GOODREADS_LINK = "discoverV2.ratings.goodreadsLink"

    fun intentTile(key: String) = "discoverV2.intent.$key"           // keys: under2h, classics, drama, library
    fun mosaic(key: String) = "discoverV2.mosaic.$key"               // keys: classics, apple, audible
    fun chartsTab(key: String) = "discoverV2.chartsTab.$key"         // ShelfSource.key values
    fun newReleaseOption(sourceName: String) = "discoverV2.newReleaseOption.$sourceName" // "all" or BookSource.name
    fun cardTag(moduleKey: String, itemKey: String) = "discoverV2.card.$moduleKey.$itemKey"
    fun cardRatingTag(moduleKey: String, itemKey: String) = "discoverV2.rating.$moduleKey.$itemKey"
    fun followRowTag(eventId: String) = "discoverV2.follow.$eventId"
    fun ratingRowTag(providerId: String, storefront: String) = "discoverV2.ratingRow.$providerId.$storefront"
}
