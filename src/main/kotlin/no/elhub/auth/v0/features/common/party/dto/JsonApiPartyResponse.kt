package no.elhub.auth.v0.features.common.party.dto

import no.elhub.auth.common.auth.AuthorizationParty
import no.elhub.auth.common.auth.PartyType
import no.elhub.devxp.jsonapi.model.JsonApiRelationshipData
import no.elhub.devxp.jsonapi.model.JsonApiRelationshipToOne

fun AuthorizationParty.toJsonApiRelationship() =
    JsonApiRelationshipToOne(
        data = JsonApiRelationshipData(
            type = when (type) {
                PartyType.MarketEntity -> "OrganizationEntity"
                else -> type.name
            },
            id = this.id
        )
    )
