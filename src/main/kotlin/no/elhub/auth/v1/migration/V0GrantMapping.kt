package no.elhub.auth.v1.migration

import kotlinx.datetime.LocalDate
import no.elhub.auth.v1.common.startOfDayOslo
import no.elhub.auth.v1.domain.AuthorizationGrant
import no.elhub.auth.v1.domain.AuthorizationGrantSourceType
import no.elhub.auth.v1.domain.AuthorizationGrantStatus
import no.elhub.auth.v1.domain.AuthorizationGrantType
import no.elhub.auth.v1.domain.AuthorizationScopeConstraint
import no.elhub.auth.v1.domain.AuthorizationScopeConstraintAttribute
import no.elhub.auth.v1.domain.AuthorizationScopeConstraintKind
import no.elhub.auth.v1.domain.GrantedAuthorizationScope
import no.elhub.auth.v1.domain.MeteringPointContractType
import no.elhub.auth.v1.domain.MeteringPointId
import no.elhub.auth.v1.domain.PermissionCapability
import no.elhub.auth.v1.domain.RequestedAuthorizationScope
import no.elhub.auth.v1.domain.ResourceConstraint
import no.elhub.auth.v1.domain.ResourceType
import no.elhub.auth.v1.domain.grantValidityStatus
import kotlin.time.Instant
import kotlin.time.toKotlinInstant
import kotlin.uuid.toKotlinUuid
import no.elhub.auth.v0.features.grants.AuthorizationGrant as V0Grant
import no.elhub.auth.v0.features.grants.AuthorizationScope as V0Scope

class V0MappingException(message: String) : IllegalArgumentException(message)

fun V0Scope.toV1RequestedScope(moveInDate: String? = null): RequestedAuthorizationScope {
    if (authorizedResourceType != V0Scope.AuthorizationResource.MeteringPoint) {
        throw V0MappingException("Scope $id: unsupported resource type $authorizedResourceType")
    }
    val contractTypes = when (permissionType) {
        V0Scope.PermissionType.ChangeOfBalanceSupplierForPerson -> {
            if (moveInDate != null) throw V0MappingException("Scope $id: supplier change cannot have a move-in date")
            setOf(MeteringPointContractType.EnergySupplier)
        }

        V0Scope.PermissionType.MoveInAndChangeOfBalanceSupplierForPerson ->
            setOf(MeteringPointContractType.EndUser, MeteringPointContractType.EnergySupplier)
    }
    val contractValidFrom = moveInDate?.let {
        try {
            LocalDate.parse(it).startOfDayOslo()
        } catch (_: IllegalArgumentException) {
            throw V0MappingException("Scope $id: invalid move-in date")
        }
    }
    return RequestedAuthorizationScope(
        resourceType = ResourceType.MeteringPointContract,
        constraints = listOf(
            AuthorizationScopeConstraint(
                AuthorizationScopeConstraintKind.AppliesTo,
                AuthorizationScopeConstraintAttribute.MeteringPointId,
                ResourceConstraint.MeteringPoints(setOf(MeteringPointId.create(authorizedResourceId))),
            ),
            AuthorizationScopeConstraint(
                AuthorizationScopeConstraintKind.AllowedChanges,
                AuthorizationScopeConstraintAttribute.ContractType,
                ResourceConstraint.ContractTypes(contractTypes),
            ),
        ) + listOfNotNull(
            contractValidFrom?.let {
                AuthorizationScopeConstraint(
                    AuthorizationScopeConstraintKind.AllowedChanges,
                    AuthorizationScopeConstraintAttribute.ValidFrom,
                    ResourceConstraint.ValidFrom(it),
                )
            },
        ),
    )
}

fun V0Grant.toV1Grant(scopes: List<V0Scope>, now: Instant): AuthorizationGrant {
    val scopesById = scopes.associateBy { it.id }
    if (scopeIds.isEmpty() || scopeIds.distinct().size != scopeIds.size ||
        scopesById.size != scopes.size || scopesById.keys != scopeIds.toSet()
    ) {
        throw V0MappingException("Grant $id: expected exactly its linked scopes, without missing or duplicate IDs")
    }
    // moveInDate is the only grant property v0 writes. it becomes a scope constraint.
    if (properties.any { it.grantId != id || it.key != "moveInDate" } || properties.size > 1) {
        throw V0MappingException("Grant $id: expected at most one moveInDate property belonging to this grant")
    }
    val orderedScopes = scopeIds.map { scopesById.getValue(it) }
    val moveInDate = properties.singleOrNull()?.value
    val validFrom = validFrom.toInstant().toKotlinInstant()
    val validTo = validTo.toInstant().toKotlinInstant()
    return AuthorizationGrant(
        id = id.toKotlinUuid(),
        type = AuthorizationGrantType.Consumable,
        sourceType = when (sourceType) {
            V0Grant.SourceType.Request -> AuthorizationGrantSourceType.Request
            V0Grant.SourceType.Document -> AuthorizationGrantSourceType.Document
        },
        sourceId = sourceId.toKotlinUuid(),
        principal = grantedFor,
        grantedBy = grantedBy,
        grantedTo = grantedTo,
        approvedBy = grantedBy,
        status = when (grantStatus) {
            V0Grant.Status.Active -> grantValidityStatus(validFrom, validTo, now)
            V0Grant.Status.Exhausted -> AuthorizationGrantStatus.Exhausted
            V0Grant.Status.Revoked -> AuthorizationGrantStatus.Revoked
        },
        validFrom = validFrom,
        validTo = validTo,
        createdAt = createdAt.toInstant().toKotlinInstant(),
        updatedAt = updatedAt.toInstant().toKotlinInstant(),
        scopes = orderedScopes.map {
            val requested = it.toV1RequestedScope(moveInDate)
            GrantedAuthorizationScope(PermissionCapability.Write, requested.resourceType, requested.constraints)
        },
    )
}
