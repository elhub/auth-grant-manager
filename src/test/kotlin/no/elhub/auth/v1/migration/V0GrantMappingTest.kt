package no.elhub.auth.v1.migration

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.elhub.auth.common.auth.AuthorizationParty
import no.elhub.auth.common.auth.PartyType
import no.elhub.auth.v0.features.grants.AuthorizationGrant
import no.elhub.auth.v0.features.grants.AuthorizationScope
import no.elhub.auth.v0.features.grants.common.AuthorizationGrantProperty
import no.elhub.auth.v1.domain.AuthorizationGrantSourceType
import no.elhub.auth.v1.domain.AuthorizationGrantStatus
import no.elhub.auth.v1.domain.AuthorizationGrantType
import no.elhub.auth.v1.domain.AuthorizationScopeConstraint
import no.elhub.auth.v1.domain.AuthorizationScopeConstraintAttribute
import no.elhub.auth.v1.domain.AuthorizationScopeConstraintKind
import no.elhub.auth.v1.domain.DomainError
import no.elhub.auth.v1.domain.MeteringPointContractType
import no.elhub.auth.v1.domain.MeteringPointId
import no.elhub.auth.v1.domain.PermissionCapability
import no.elhub.auth.v1.domain.RequestedAuthorizationScope
import no.elhub.auth.v1.domain.ResourceConstraint
import no.elhub.auth.v1.domain.ResourceType
import java.time.OffsetDateTime
import java.util.UUID
import kotlin.time.Instant
import kotlin.uuid.toKotlinUuid

class V0GrantMappingTest : FunSpec({
    val createdAt = OffsetDateTime.parse("2025-01-15T12:34:56.123456+01:00")
    val scope = AuthorizationScope(
        id = UUID.fromString("00000000-0000-0000-0000-000000000001"),
        authorizedResourceType = AuthorizationScope.AuthorizationResource.MeteringPoint,
        authorizedResourceId = "707057500000000001",
        permissionType = AuthorizationScope.PermissionType.ChangeOfBalanceSupplierForPerson,
        createdAt = createdAt.minusDays(1),
    )
    val moveInScope = scope.copy(permissionType = AuthorizationScope.PermissionType.MoveInAndChangeOfBalanceSupplierForPerson)
    val grant = AuthorizationGrant(
        id = UUID.fromString("00000000-0000-0000-0000-000000000002"),
        grantStatus = AuthorizationGrant.Status.Active,
        grantedFor = AuthorizationParty("person-id", PartyType.Person),
        grantedBy = AuthorizationParty("person-id", PartyType.Person),
        grantedTo = AuthorizationParty("1234567890123", PartyType.MarketEntity),
        grantedAt = createdAt,
        validFrom = OffsetDateTime.parse("2025-01-15T00:00:00+01:00"),
        createdAt = createdAt,
        updatedAt = createdAt.plusHours(1),
        validTo = OffsetDateTime.parse("2026-01-15T00:00:00+01:00"),
        sourceType = AuthorizationGrant.SourceType.Request,
        sourceId = UUID.fromString("00000000-0000-0000-0000-000000000003"),
        scopeIds = listOf(scope.id),
        properties = emptyList(),
    )

    // consider this to be the current time, when using functions that parameterize "now"
    // e.g. for deciding when a grant has expired.
    val now = Instant.parse("2025-06-01T00:00:00Z")

    val meteringPointConstraint = AuthorizationScopeConstraint(
        AuthorizationScopeConstraintKind.AppliesTo,
        AuthorizationScopeConstraintAttribute.MeteringPointId,
        ResourceConstraint.MeteringPoints(setOf(MeteringPointId.create(scope.authorizedResourceId))),
    )

    test("supplier change allows only energy supplier contract changes on the original metering point") {
        scope.toV1RequestedScope() shouldBe RequestedAuthorizationScope(
            ResourceType.MeteringPointContract,
            listOf(
                meteringPointConstraint,
                AuthorizationScopeConstraint(
                    AuthorizationScopeConstraintKind.AllowedChanges,
                    AuthorizationScopeConstraintAttribute.ContractType,
                    ResourceConstraint.ContractTypes(setOf(MeteringPointContractType.EnergySupplier)),
                ),
            ),
        )
    }

    test("move-in without a date allows both contract types without a date constraint") {
        moveInScope.toV1RequestedScope() shouldBe RequestedAuthorizationScope(
            ResourceType.MeteringPointContract,
            listOf(
                meteringPointConstraint,
                AuthorizationScopeConstraint(
                    AuthorizationScopeConstraintKind.AllowedChanges,
                    AuthorizationScopeConstraintAttribute.ContractType,
                    ResourceConstraint.ContractTypes(setOf(MeteringPointContractType.EndUser, MeteringPointContractType.EnergySupplier)),
                ),
            ),
        )
    }

    test("move-in dates' contract start get restricted to Oslo midnight") {
        val domainDatesToStoredTimestamp = listOf(
            "2025-01-15" to "2025-01-14T23:00:00Z",
            "2025-07-15" to "2025-07-14T22:00:00Z",
            "2025-03-30" to "2025-03-29T23:00:00Z",
            "2025-10-26" to "2025-10-25T22:00:00Z",
            "2024-02-29" to "2024-02-28T23:00:00Z",
        )
        for ([date, expectedTimestamp] in domainDatesToStoredTimestamp) {
            moveInScope.toV1RequestedScope(date).constraints shouldBe
                moveInScope.toV1RequestedScope().constraints + AuthorizationScopeConstraint(
                    AuthorizationScopeConstraintKind.AllowedChanges,
                    AuthorizationScopeConstraintAttribute.ValidFrom,
                    ResourceConstraint.ValidFrom(Instant.parse(expectedTimestamp)),
                )
        }
    }

    test("unsupported resource types fail rather than produce unrestricted scopes") {
        AuthorizationScope.AuthorizationResource.entries.filter { it != AuthorizationScope.AuthorizationResource.MeteringPoint }.forEach {
            shouldThrow<V0MappingException> { scope.copy(authorizedResourceType = it).toV1RequestedScope() }
        }
    }

    test("invalid metering point identifiers fail validation") {
        shouldThrow<DomainError.InvalidMeteringPointId> { scope.copy(authorizedResourceId = "invalid").toV1RequestedScope() }
    }

    test("invalid move-in dates fail rather than lose their restriction") {
        listOf("", "2025-02-30", "not-a-date").forEach { date ->
            shouldThrow<V0MappingException> { moveInScope.toV1RequestedScope(date) }
        }
    }

    test("supplier change does not silently accept a move-in restriction") {
        shouldThrow<V0MappingException> { scope.toV1RequestedScope("2025-01-15") }
    }

    test("grant mapping preserves identity roles evidence links and original validity") {
        with(grant.toV1Grant(listOf(scope), now)) {
            id shouldBe grant.id.toKotlinUuid()
            type shouldBe AuthorizationGrantType.Consumable
            sourceType shouldBe AuthorizationGrantSourceType.Request
            sourceId shouldBe grant.sourceId.toKotlinUuid()
            principal shouldBe grant.grantedFor
            grantedBy shouldBe grant.grantedBy
            approvedBy shouldBe grant.grantedBy
            grantedTo shouldBe grant.grantedTo
            this.createdAt shouldBe Instant.parse("2025-01-15T11:34:56.123456Z")
            updatedAt shouldBe Instant.parse("2025-01-15T12:34:56.123456Z")
            validFrom shouldBe Instant.parse("2025-01-14T23:00:00Z")
            validTo shouldBe Instant.parse("2026-01-14T23:00:00Z")
            status shouldBe AuthorizationGrantStatus.Active
            scopes.single().capability shouldBe PermissionCapability.Write
            scopes.single().resourceType shouldBe ResourceType.MeteringPointContract
            scopes.single().constraints shouldBe scope.toV1RequestedScope().constraints
        }
        grant.copy(sourceType = AuthorizationGrant.SourceType.Document).toV1Grant(listOf(scope), now)
            .sourceType shouldBe AuthorizationGrantSourceType.Document
    }

    test("move-in date property becomes a contract restriction without changing grant validity") {
        (val validFrom, val scopes) = grant.copy(properties = listOf(AuthorizationGrantProperty(grant.id, "moveInDate", "2025-07-15")))
            .toV1Grant(listOf(moveInScope), now)
        scopes.single().constraints shouldBe moveInScope.toV1RequestedScope("2025-07-15").constraints
        validFrom shouldBe Instant.parse("2025-01-14T23:00:00Z")
    }

    test("multiple scopes remain one consumable grant in original link order") {
        val second = scope.copy(id = UUID.fromString("00000000-0000-0000-0000-000000000004"), authorizedResourceId = "707057500000000002")
        val mapped = grant.copy(scopeIds = listOf(scope.id, second.id)).toV1Grant(listOf(second, scope), now)
        mapped.id shouldBe grant.id.toKotlinUuid()
        mapped.scopes.map { it.constraints } shouldBe listOf(scope, second).map { it.toV1RequestedScope().constraints }
    }

    test("grant with stored status active has correct derived statuses at different times") {
        val timesToExpectedStatus = listOf(
            "2025-01-14T22:59:59Z" to AuthorizationGrantStatus.Pending,
            "2025-01-14T23:00:00Z" to AuthorizationGrantStatus.Active,
            "2026-01-14T22:59:59Z" to AuthorizationGrantStatus.Active,
            "2026-01-14T23:00:00Z" to AuthorizationGrantStatus.Expired,
        )
        for ([time, expectedStatus] in timesToExpectedStatus) {
            grant.toV1Grant(listOf(scope), Instant.parse(time)).status shouldBe expectedStatus
        }
    }

    test("exhausted and revoked states are correctly mapped") {
        grant.copy(grantStatus = AuthorizationGrant.Status.Exhausted)
            .toV1Grant(listOf(scope), Instant.parse("2030-01-01T00:00:00Z")).status shouldBe AuthorizationGrantStatus.Exhausted

        grant.copy(grantStatus = AuthorizationGrant.Status.Revoked)
            .toV1Grant(listOf(scope), Instant.parse("2030-01-01T00:00:00Z")).status shouldBe AuthorizationGrantStatus.Revoked
    }

    test("incomplete or ambiguous scope associations fail") {
        shouldThrow<V0MappingException> { grant.toV1Grant(emptyList(), now) }
        shouldThrow<V0MappingException> { grant.toV1Grant(listOf(scope, scope), now) }
        shouldThrow<V0MappingException> { grant.copy(scopeIds = emptyList()).toV1Grant(emptyList(), now) }
        shouldThrow<V0MappingException> { grant.copy(scopeIds = listOf(scope.id, scope.id)).toV1Grant(listOf(scope), now) }
        shouldThrow<V0MappingException> { grant.toV1Grant(listOf(scope, scope.copy(id = grant.id)), now) }
    }

    test("unexpected, duplicate or misassociated grant properties fail") {
        val property = AuthorizationGrantProperty(grant.id, "moveInDate", "2025-07-15")
        shouldThrow<V0MappingException> { grant.copy(properties = listOf(property, property)).toV1Grant(listOf(moveInScope), now) }
        shouldThrow<V0MappingException> { grant.copy(properties = listOf(property.copy(grantId = grant.sourceId))).toV1Grant(listOf(moveInScope), now) }
        shouldThrow<V0MappingException> { grant.copy(properties = listOf(property.copy(key = "unknown"))).toV1Grant(listOf(moveInScope), now) }
    }
})
