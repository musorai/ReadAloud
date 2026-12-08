package org.readaloud.app.data.repository

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.readaloud.app.data.local.db.dao.FollowDao
import org.readaloud.app.data.local.db.entity.FollowEntity
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.Follow
import org.readaloud.app.domain.model.FollowEntityType
import org.readaloud.app.domain.repository.FollowRepository

@Singleton
class RoomFollowRepository @Inject constructor(
    private val dao: FollowDao,
) : FollowRepository {

    override fun observeFollows(): Flow<List<Follow>> =
        dao.observeAll().map { list -> list.mapNotNull { it.toDomain() } }

    override fun observeFollows(type: FollowEntityType): Flow<List<Follow>> =
        dao.observeByType(type.name).map { list -> list.mapNotNull { it.toDomain() } }

    override suspend fun isFollowing(
        type: FollowEntityType,
        source: BookSource,
        externalId: String,
    ): Boolean = dao.get(type.name, source.name, externalId) != null

    override suspend fun follow(
        type: FollowEntityType,
        source: BookSource,
        externalId: String,
        displayName: String,
    ) {
        // Deterministic id from the provider-scoped identity keeps re-following
        // idempotent (upsert) and unfollow a single delete by identity.
        // A re-follow must not wipe the persisted cross-provider partner (K3).
        val existing = dao.get(type.name, source.name, externalId)
        dao.upsert(
            FollowEntity(
                id = followId(type, source, externalId),
                type = type.name,
                source = source.name,
                externalId = externalId,
                displayName = displayName,
                followedAt = System.currentTimeMillis(),
                partnerSource = existing?.partnerSource,
                partnerExternalId = existing?.partnerExternalId,
                partnerName = existing?.partnerName,
                partnerResolvedAt = existing?.partnerResolvedAt,
            ),
        )
    }

    override suspend fun unfollow(type: FollowEntityType, source: BookSource, externalId: String) {
        dao.delete(type.name, source.name, externalId)
    }

    override suspend fun setPartner(
        type: FollowEntityType,
        source: BookSource,
        externalId: String,
        partner: org.readaloud.app.domain.model.SeriesPartner?,
    ) {
        dao.updatePartner(
            type = type.name,
            source = source.name,
            externalId = externalId,
            partnerSource = partner?.source?.name,
            partnerExternalId = partner?.externalId,
            partnerName = partner?.name,
            partnerResolvedAt = partner?.resolvedAt,
        )
    }

    private fun followId(type: FollowEntityType, source: BookSource, externalId: String) =
        "${type.name}:${source.name}:$externalId"

    private fun FollowEntity.toDomain(): Follow? {
        val entityType = FollowEntityType.fromStored(type) ?: return null
        val bookSource = try {
            BookSource.valueOf(source)
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
        val pSource = partnerSource
        val pExternalId = partnerExternalId
        val pName = partnerName
        val partner = if (pSource != null && pExternalId != null && pName != null) {
            try {
                BookSource.valueOf(pSource)
            } catch (_: IllegalArgumentException) {
                null
            }?.let {
                org.readaloud.app.domain.model.SeriesPartner(
                    source = it,
                    externalId = pExternalId,
                    name = pName,
                    resolvedAt = partnerResolvedAt ?: 0L,
                )
            }
        } else {
            null
        }
        return Follow(
            id = id,
            type = entityType,
            source = bookSource,
            externalId = externalId,
            displayName = displayName,
            followedAt = followedAt,
            partner = partner,
        )
    }
}