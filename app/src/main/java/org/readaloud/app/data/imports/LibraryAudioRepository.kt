// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.data.imports

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.readaloud.app.data.local.db.ReadAloudDatabase
import org.readaloud.app.data.local.db.entity.LibraryAudioResult
import org.readaloud.app.data.local.db.entity.LibraryScanPolicy
import org.readaloud.app.data.local.toDomain
import org.readaloud.app.domain.model.AppSettings
import org.readaloud.app.domain.model.Book
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.DiscoveryScope
import org.readaloud.app.domain.model.IaAudioType
import org.readaloud.app.domain.model.SearchQuery
import org.readaloud.app.domain.model.SeriesCrossMatcher
import org.readaloud.app.domain.model.WorkIdentity
import org.readaloud.app.domain.model.isPrivateSource
import org.readaloud.app.domain.model.normalizedAccountKey
import org.readaloud.app.domain.model.persistedJson
import org.readaloud.app.domain.repository.BookRepository
import org.readaloud.app.domain.repository.SettingsRepository
import org.readaloud.app.util.catching

enum class LibraryAudioState { UNCHECKED, FOUND, NO_MATCH, INCOMPLETE, FAILED }
enum class LibraryConsentState { ACTIVE, PAUSED, REVOKED }

@Serializable
data class LibraryAudioOption(
    val id: String,
    val source: BookSource,
    val title: String,
    val narrator: String?,
    val workKey: String? = null,
    val seriesId: String? = null,
    val seriesName: String? = null,
    val account: String? = null,
    val seriesPosition: String? = null,
) {
    fun matchesAccount(settings: AppSettings): Boolean =
        !source.isPrivateSource() ||
            (account != null && account == libraryPersonalOrigin(settings))
}

data class LibraryAudioEvidence(
    val options: List<LibraryAudioOption>,
    val state: LibraryAudioState,
    val checkedAt: Long?,
)

data class LibraryScanInfo(
    val state: LibraryConsentState? = null,
    val eligible: List<BookSource> = emptyList(),
    val selected: Set<BookSource> = emptySet(),
    val checked: Int = 0,
    val total: Int = 0,
    val lastScan: Long? = null,
    val personalSourceEnabled: Boolean = false,
)

@Singleton
class LibraryAudioRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: ReadAloudDatabase,
    private val collection: LibraryImportRepository,
    private val books: BookRepository,
    private val settings: SettingsRepository,
    private val json: Json = persistedJson,
) {
    private val dao = database.libraryAudioDao()
    private val actions = Mutex()
    private val scan = Mutex()
    private val work get() = WorkManager.getInstance(context)

    val scanInfo = combine(dao.observePolicy(), settings.settings) { policy, current ->
        val eligible = publicSources(current)
        val valid = policy?.eligibility == sourceNames(eligible)
        LibraryScanInfo(
            state = if (policy == null) null else if (!valid) LibraryConsentState.REVOKED else LibraryConsentState.valueOf(policy.state),
            eligible = eligible,
            selected = policy?.recipients?.let(::parseSources).orEmpty(),
            checked = policy?.checked ?: 0,
            total = policy?.total ?: 0,
            lastScan = policy?.lastScan,
            personalSourceEnabled = DiscoveryScope.isEnabled(BookSource.ABS_SERVER, current),
        )
    }.distinctUntilChanged()

    val evidence = combine(
        collection.holdings, dao.observeResults(), dao.observePolicy(), settings.settings,
        database.chapterDao().observeBooksWithDownloads(),
    ) { holdings, entries, policy, prefs, local ->
        val downloads = local.map { it.toDomain() }.groupBy { WorkIdentity.normalizeTitle(it.title) }
        val eligible = DiscoveryScope.enabledSources(prefs)
        val eligibleNames = eligible.mapTo(mutableSetOf(), BookSource::name)
        val reusePublic = policy != null && policy.state != LibraryConsentState.REVOKED.name &&
            policy.eligibility == sourceNames(publicSources(prefs))
        val byHolding = entries.filter {
            val recipient = BookSource.fromStoredOrNull(it.recipient)
            if (recipient?.isPrivateSource() == true) {
                it.generation == personalOrigin(prefs) && recipient in eligible
            } else {
                reusePublic && it.generation == policy.generation &&
                    it.recipient in eligibleNames && it.recipient in policy.recipients.split(',')
            }
        }.groupBy(LibraryAudioResult::holdingId)
        holdings.associate { holding ->
            val localOptions = downloads[WorkIdentity.normalizeTitle(holding.book.title)].orEmpty()
                .filter { !it.source.isPrivateSource() && matches(holding.book, it) }.map { it.audioOption() }
            val group = byHolding[holding.key.routeId].orEmpty().filter { it.basis == basis(holding.book) }
            val remoteOptions = group.flatMap {
                runCatching { json.decodeFromString<List<LibraryAudioOption>>(it.recordings) }.getOrDefault(emptyList())
            }.filter { it.matchesAccount(prefs) }
            val options = (localOptions + remoteOptions).distinctBy { it.source to it.id }
            val state = when {
                options.isNotEmpty() -> LibraryAudioState.FOUND
                group.any { it.state == LibraryAudioState.FAILED.name } -> LibraryAudioState.FAILED
                group.any { it.state == LibraryAudioState.INCOMPLETE.name } -> LibraryAudioState.INCOMPLETE
                group.isNotEmpty() -> LibraryAudioState.NO_MATCH
                else -> LibraryAudioState.UNCHECKED
            }
            holding.key.routeId to LibraryAudioEvidence(options, state, group.maxOfOrNull { it.checkedAt })
        }
    }

    suspend fun checkPersonal(holding: LibraryHolding) {
        val prefs = settings.settings.first()
        if (!DiscoveryScope.isEnabled(BookSource.ABS_SERVER, prefs)) return
        val origin = personalOrigin(prefs) ?: return
        val result = lookup(holding, BookSource.ABS_SERVER, origin)
        database.withTransaction {
            val current = settings.settings.first()
            if (personalOrigin(current) == origin && DiscoveryScope.isEnabled(BookSource.ABS_SERVER, current)) {
                dao.saveResult(result)
            }
        }
    }

    suspend fun approve(recipients: Set<BookSource>, shown: List<BookSource>, wifiOnly: Boolean): Boolean = actions.withLock {
        val eligible = publicSources(settings.settings.first())
        if (eligible != shown || recipients.isEmpty() || !eligible.containsAll(recipients)) return@withLock false
        val policy = LibraryScanPolicy(
            generation = UUID.randomUUID().toString(),
            state = LibraryConsentState.ACTIVE.name,
            recipients = sourceNames(recipients),
            eligibility = sourceNames(eligible),
            wifiOnly = wifiOnly,
        )
        database.withTransaction {
            dao.clearPublicResults()
            dao.savePolicy(policy)
        }
        schedule(policy, now = true, replace = true)
        true
    }

    suspend fun pause() = actions.withLock {
        val policy = dao.policy() ?: return@withLock
        if (policy.state != LibraryConsentState.ACTIVE.name) return@withLock
        dao.savePolicy(policy.copy(state = LibraryConsentState.PAUSED.name))
        cancelScheduled()
    }

    suspend fun resume(): Boolean = actions.withLock {
        val policy = dao.policy() ?: return@withLock false
        if (policy.state != LibraryConsentState.PAUSED.name || !valid(policy)) return@withLock false
        val active = policy.copy(state = LibraryConsentState.ACTIVE.name)
        dao.savePolicy(active)
        schedule(active, now = true, replace = true)
        true
    }

    suspend fun retry() = actions.withLock {
        val policy = dao.policy() ?: return@withLock
        if (policy.state == LibraryConsentState.ACTIVE.name && valid(policy)) {
            dao.clearFailedResults(policy.generation)
            schedule(policy, now = true)
        }
    }

    suspend fun revoke() = actions.withLock {
        val policy = dao.policy() ?: return@withLock
        database.withTransaction {
            dao.savePolicy(policy.copy(state = LibraryConsentState.REVOKED.name, recipients = "", checked = 0, total = 0))
            dao.clearPublicResults()
        }
        cancelScheduled()
    }

    suspend fun maintainSchedule() {
        settings.settings.map(::publicSources).distinctUntilChanged().collect {
            actions.withLock {
                val policy = dao.policy() ?: return@withLock
                if (policy.state == LibraryConsentState.REVOKED.name) return@withLock
                if (!valid(policy)) {
                    database.withTransaction {
                        dao.savePolicy(policy.copy(state = LibraryConsentState.REVOKED.name, recipients = "", checked = 0, total = 0))
                        dao.clearPublicResults()
                    }
                    cancelScheduled()
                } else if (policy.state == LibraryConsentState.ACTIVE.name) {
                    schedule(policy, now = policy.lastScan == null)
                }
            }
        }
    }

    /** Worker and UI status updates share one persisted generation. */
    internal suspend fun runScan(generation: String): Boolean = scan.withLock {
        val policy = dao.policy() ?: return@withLock true
        if (policy.generation != generation || !canRun(policy)) return@withLock true
        if (policy.wifiOnly && !isWifi()) return@withLock false
        val eligible = parseSources(policy.recipients)
        val holdings = collection.holdings.first()
        val results = dao.results().filter { it.generation == generation }.groupBy { it.holdingId }
        val now = System.currentTimeMillis()
        val pending = holdings.filter { item ->
            val prior = results[item.key.routeId].orEmpty()
            val fingerprint = basis(item.book)
            eligible.any { source ->
                prior.none {
                    it.isFreshFor(source, fingerprint, now)
                }
            }
        }.sortedWith(compareByDescending<LibraryHolding> { isFiveStarSchedulingRating(it.rating) }
            .thenBy { it.status == LibraryReadingStatus.FINISHED }
            .thenBy { results[it.key.routeId]?.minOfOrNull(LibraryAudioResult::checkedAt) ?: 0L })
        val slice = pending.take(MAX_HOLDINGS_PER_RUN)

        coroutineScope {
            val batch = async(start = CoroutineStart.LAZY) {
                recordProgress(policy, 0, slice.size, complete = false)
                for ((index, holding) in slice.withIndex()) {
                    val prior = results[holding.key.routeId].orEmpty()
                    for (source in eligible) {
                        if (!canRun(policy) || policy.wifiOnly && !isWifi()) return@async false
                        if (prior.any { it.isFreshFor(source, basis(holding.book), now) }) continue
                        val result = lookup(holding, source, generation)
                        database.withTransaction {
                            if (canRun(policy) && (!policy.wifiOnly || isWifi())) dao.saveResult(result)
                        }
                    }
                    recordProgress(policy, index + 1, slice.size, complete = false)
                }
                recordProgress(policy, slice.size, slice.size, complete = true)
                true
            }
            val invalidation = launch(start = CoroutineStart.UNDISPATCHED) {
                combine(dao.observePolicy(), settings.settings) { current, prefs ->
                    current?.generation == generation && current.state == LibraryConsentState.ACTIVE.name &&
                        current.eligibility == sourceNames(publicSources(prefs))
                }.first { !it }
                batch.cancel()
            }
            try {
                batch.await()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                currentCoroutineContext().ensureActive()
                true
            } finally {
                invalidation.cancel()
            }
        }
    }

    private suspend fun recordProgress(policy: LibraryScanPolicy, checked: Int, total: Int, complete: Boolean) {
        database.withTransaction {
            val current = dao.policy()
            if (current == null || current.generation != policy.generation || !canRun(policy)) return@withTransaction
            dao.savePolicy(current.copy(
                checked = checked, total = total,
                lastScan = if (complete) System.currentTimeMillis() else current.lastScan,
            ))
        }
    }

    private suspend fun canRun(policy: LibraryScanPolicy): Boolean {
        val current = dao.policy()
        return current?.generation == policy.generation && current.state == LibraryConsentState.ACTIVE.name && valid(current)
    }

    private suspend fun valid(policy: LibraryScanPolicy) = policy.eligibility == sourceNames(publicSources(settings.settings.first()))

    private suspend fun lookup(holding: LibraryHolding, source: BookSource, generation: String): LibraryAudioResult {
        val response = withTimeoutOrNull(QUERY_TIMEOUT_MS) {
            catching {
                books.search(SearchQuery(
                    query = holding.book.title, source = source, audioType = IaAudioType.AUDIOBOOKS,
                    languageOverride = emptyList(), useQueryCache = false,
                    deadlineAt = System.currentTimeMillis() + QUERY_TIMEOUT_MS,
                ))
            }.getOrNull()
        }
        val options = response?.books.orEmpty()
            .filter { it.source == source && matches(holding.book, it) }
            .distinctBy(Book::id).take(20).map { it.audioOption(generation.takeIf { source.isPrivateSource() }) }
        val state = when {
            options.isNotEmpty() -> LibraryAudioState.FOUND
            response == null -> LibraryAudioState.FAILED
            response.partial || response.fullPage || response.fromCache -> LibraryAudioState.INCOMPLETE
            else -> LibraryAudioState.NO_MATCH
        }
        return LibraryAudioResult(holding.key.routeId, source.name, generation, System.currentTimeMillis(),
            basis(holding.book), state.name, json.encodeToString(options))
    }

    private fun schedule(policy: LibraryScanPolicy, now: Boolean, replace: Boolean = false) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (policy.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val input = workDataOf(LibraryScanWorker.GENERATION to policy.generation)
        work.enqueueUniquePeriodicWork(
            PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<LibraryScanWorker>(2, TimeUnit.HOURS)
                .setInitialDelay(2, TimeUnit.HOURS).setConstraints(constraints).setInputData(input).build(),
        )
        if (now) work.enqueueUniqueWork(
            IMMEDIATE_WORK, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LibraryScanWorker>().setConstraints(constraints).setInputData(input).build(),
        )
    }

    private fun cancelScheduled() {
        work.cancelUniqueWork(IMMEDIATE_WORK)
        work.cancelUniqueWork(PERIODIC_WORK)
    }

    private fun isWifi(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager?.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun personalOrigin(prefs: AppSettings) = libraryPersonalOrigin(prefs)
    private fun publicSources(prefs: AppSettings) = DiscoveryScope.enabledSources(prefs)
        .filter { !it.isPrivateSource() && it != BookSource.YOUTUBE } // YouTube uploader != author: never library-match
    private fun sourceNames(sources: Collection<BookSource>) = sources.sortedBy(BookSource::ordinal).joinToString(",", transform = BookSource::name)
    private fun parseSources(names: String) = BookSource.entries.filterTo(mutableSetOf()) { it.name in names.split(',') }
    private fun LibraryAudioResult.isFreshFor(source: BookSource, fingerprint: String, now: Long): Boolean {
        val timeout = if (state == LibraryAudioState.FAILED.name) RETRY_FAILURE_MS else REFRESH_MS
        return recipient == source.name && basis == fingerprint && now - checkedAt in 0 until timeout
    }

    private fun basis(book: ImportedBook) = libraryDigest(book.title, book.author)
    private fun matches(book: ImportedBook, candidate: Book): Boolean =
        SeriesCrossMatcher.authorTokens(book.author).isNotEmpty() &&
            SeriesCrossMatcher.authorTokens(candidate.author).isNotEmpty() &&
            WorkIdentity.matches(book.title, book.author, candidate.title, candidate.author)

    private companion object {
        const val PERIODIC_WORK = "private-library-audio-periodic"
        const val IMMEDIATE_WORK = "private-library-audio-now"
        const val MAX_HOLDINGS_PER_RUN = 8
        const val QUERY_TIMEOUT_MS = 12_000L
        const val RETRY_FAILURE_MS = 6 * 60 * 60 * 1000L
        const val REFRESH_MS = 14 * 24 * 60 * 60 * 1000L
    }
}

internal fun isFiveStarSchedulingRating(rating: Number?): Boolean = rating?.toDouble() == 5.0

internal fun libraryPersonalOrigin(prefs: AppSettings): String? {
    val normalized = BookSource.ABS_SERVER
        .normalizedAccountKey(prefs.absUrl, prefs.absUsername, prefs.absLibraryId)
    if (normalized != null) return libraryDigest(normalized)
    // Preserve URL-only legacy holdings under their exact old identity. They
    // remain scoped to that URL/library and are never mapped to a named user.
    return if (prefs.absUrl.isNotBlank() && prefs.absUsername.isBlank()) {
        libraryDigest(prefs.absUrl, prefs.absUsername, prefs.absLibraryId)
    } else {
        null
    }
}

private fun Book.audioOption(account: String? = null) =
    LibraryAudioOption(id, source, title, narrator, workKey, seriesId, seriesName, account, seriesPosition)
