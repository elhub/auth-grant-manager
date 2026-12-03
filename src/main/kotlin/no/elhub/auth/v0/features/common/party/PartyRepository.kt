package no.elhub.auth.v0.features.common.party

import arrow.core.Either
import no.elhub.auth.common.auth.PartyType
import no.elhub.auth.v0.features.common.RepositoryReadError
import no.elhub.auth.v0.features.common.RepositoryWriteError
import no.elhub.auth.v0.features.common.currentTimeUtc
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.java.UUIDTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.postgresql.util.PGobject
import org.slf4j.LoggerFactory
import java.time.OffsetDateTime
import java.util.UUID

interface PartyRepository {
    fun findOrInsert(type: PartyType, partyId: String): Either<RepositoryWriteError, AuthorizationPartyRecord>
    fun find(id: UUID): Either<RepositoryReadError, AuthorizationPartyRecord>
}

class ExposedPartyRepository : PartyRepository {

    private val logger = LoggerFactory.getLogger(ExposedPartyRepository::class.java)

    override fun findOrInsert(type: PartyType, partyId: String): Either<RepositoryWriteError, AuthorizationPartyRecord> =
        Either.catch {
            AuthorizationPartyTable
                // look in the table where type == given AND resource_id = given
                .selectAll()
                .where { (AuthorizationPartyTable.type eq type) and (AuthorizationPartyTable.partyId eq partyId) }
                .singleOrNull()
                ?.toAuthorizationParty() // return if found
                ?: run {
                    // try to insert a new row -> ignore if someone else is inserting the same type
                    val ins = AuthorizationPartyTable.insertIgnore {
                        it[AuthorizationPartyTable.type] = type
                        it[AuthorizationPartyTable.partyId] = partyId
                    }
                    if (ins.resultedValues?.isNotEmpty() == true) {
                        ins.resultedValues!!.first().toAuthorizationParty() // return if created
                    } else {
                        // run the same select again if the insert was ignored
                        AuthorizationPartyTable
                            .selectAll()
                            .where { (AuthorizationPartyTable.type eq type) and (AuthorizationPartyTable.partyId eq partyId) }
                            .single()
                            .toAuthorizationParty()
                    }
                }
        }.mapLeft { error ->
            logger.error("Error occurred during findOrInsert() for authorization grant: ${error.message}")
            RepositoryWriteError.UnexpectedError
        }

    override fun find(id: UUID): Either<RepositoryReadError, AuthorizationPartyRecord> =
        Either
            .catch {
                AuthorizationPartyTable
                    .selectAll()
                    .where { AuthorizationPartyTable.id eq id }
                    .singleOrNull()
                    ?.toAuthorizationParty()
                    ?: throw NoSuchElementException("Party not found: $id")
            }
            .mapLeft { error ->
                logger.error("Error occurred during find() for authorization grant: ${error.message}")
                if (error is NoSuchElementException) {
                    RepositoryReadError.NotFoundError
                } else {
                    RepositoryReadError.UnexpectedError
                }
            }
}

object AuthorizationPartyTable : UUIDTable("auth.authorization_party") {
    private const val PARTY_TYPE_ENUM = "auth.authorization_party_type"
    private const val MARKET_ENTITY_DB_LABEL = "OrganizationEntity"

    val type = customEnumeration(
        name = "type",
        sql = PARTY_TYPE_ENUM,
        fromDb = { value ->
            when (val label = value as String) {
                MARKET_ENTITY_DB_LABEL -> PartyType.MarketEntity
                else -> PartyType.valueOf(label)
            }
        },
        toDb = { partyType ->
            PGobject().apply {
                type = PARTY_TYPE_ENUM
                value = when (partyType) {
                    PartyType.MarketEntity -> MARKET_ENTITY_DB_LABEL
                    else -> partyType.name
                }
            }
        }
    )

    val partyId = varchar("party_id", 255)
    val createdAt = timestampWithTimeZone("created_at").default(currentTimeUtc())

    init {
        index(isUnique = true, columns = arrayOf(type, partyId))
    }
}

data class AuthorizationPartyRecord(
    val id: UUID,
    val type: PartyType,
    val resourceId: String,
    val createdAt: OffsetDateTime,
)

fun ResultRow.toAuthorizationParty() = AuthorizationPartyRecord(
    id = this[AuthorizationPartyTable.id].value,
    type = this[AuthorizationPartyTable.type],
    resourceId = this[AuthorizationPartyTable.partyId],
    createdAt = this[AuthorizationPartyTable.createdAt]
)
