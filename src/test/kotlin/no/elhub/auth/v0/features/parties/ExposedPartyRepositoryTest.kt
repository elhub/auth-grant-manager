package no.elhub.auth.v0.features.parties

import arrow.core.getOrElse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import no.elhub.auth.common.auth.PartyType
import no.elhub.auth.common.config.withTransaction
import no.elhub.auth.v0.features.common.PostgresTestContainer
import no.elhub.auth.v0.features.common.PostgresTestContainerExtension
import no.elhub.auth.v0.features.common.RepositoryReadError
import no.elhub.auth.v0.features.common.party.AuthorizationPartyTable
import no.elhub.auth.v0.features.common.party.ExposedPartyRepository
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.UUID

class ExposedPartyRepositoryTest : FunSpec({
    extension(PostgresTestContainerExtension())
    val partyRepo = ExposedPartyRepository()

    beforeSpec {
        Database.connect(
            url = PostgresTestContainer.JDBC_URL,
            driver = PostgresTestContainer.DRIVER,
            user = PostgresTestContainer.USERNAME,
            password = PostgresTestContainer.PASSWORD,
        )
    }

    test("find existing by id succeeds") {
        val rid = "FIND_ME"
        withTransaction {
            val inserted = partyRepo.findOrInsert(PartyType.Person, rid).getOrElse { error(it) }
            val found = partyRepo.find(inserted.id).getOrElse { error(it) }
            found.id shouldBe inserted.id
            found.resourceId shouldBe rid
        }
    }

    test("Insert first then idempotent second") {
        val resourceId = "12345678901"
        withTransaction {
            val first = partyRepo.findOrInsert(PartyType.Person, resourceId).getOrElse { error(it) }
            val second = partyRepo.findOrInsert(PartyType.Person, resourceId).getOrElse { error(it) }

            first.id shouldBe second.id
            first.resourceId shouldBe resourceId
        }
    }

    test("findOrInsert reuses a stored market entity") {
        val resourceId = "7080005053246"
        withTransaction {
            val first = partyRepo.findOrInsert(PartyType.MarketEntity, resourceId).getOrElse { error(it) }
            val second = partyRepo.findOrInsert(PartyType.MarketEntity, resourceId).getOrElse { error(it) }

            first.id shouldBe second.id
            first.resourceId shouldBe resourceId
            second.type shouldBe PartyType.MarketEntity
        }
    }

    test("Different type same resourceId produces two rows") {
        val rid = "DUPLICATE_KEY"
        withTransaction {
            val org = partyRepo.findOrInsert(PartyType.Organization, rid).getOrElse { error(it) }
            val person = partyRepo.findOrInsert(PartyType.Person, rid).getOrElse { error(it) }
            org.id shouldNotBe person.id
        }
    }

    test("find missing returns NotFoundError") {
        val randomId = UUID.randomUUID()
        withTransaction {
            val res = partyRepo.find(randomId)
            res.isLeft() shouldBe true
            res.swap().getOrNull().shouldBeInstanceOf<RepositoryReadError.NotFoundError>()
        }
    }

    test("Concurrent same insert yields single row") {
        val rid = "RACE_TEST"
        runBlocking {
            repeat(10) {
                launch {
                    withTransaction {
                        partyRepo.findOrInsert(PartyType.Person, rid)
                    }
                }
            }
        }

        transaction {
            AuthorizationPartyTable
                .selectAll()
                .where { (AuthorizationPartyTable.type eq PartyType.Person) and (AuthorizationPartyTable.partyId eq rid) }
                .count() shouldBe 1
        }
    }

    test("Two different resourceIds stay separate") {
        val rid1 = "RID_A"
        val rid2 = "RID_B"
        withTransaction {
            val a = partyRepo.findOrInsert(PartyType.Person, rid1).getOrElse { error(it) }
            val b = partyRepo.findOrInsert(PartyType.Person, rid2).getOrElse { error(it) }
            a.id shouldNotBe b.id
        }
    }
})
