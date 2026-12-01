package no.elhub.auth.v1.common.auth

import io.ktor.server.application.ApplicationCall
import io.ktor.util.AttributeKey
import no.elhub.auth.common.auth.AuthorizationParty
import no.elhub.auth.common.auth.PartyType

typealias AuthorizationAgent = AuthorizationParty
typealias AgentType = PartyType

internal data class AuthorizedCaller(
    val actor: AuthorizationAgent,
    val principal: AuthorizationAgent,
)

internal val AuthorizedCallerKey = AttributeKey<AuthorizedCaller>("V1AuthorizedCaller")

internal val ApplicationCall.authorizedCaller: AuthorizedCaller
    get() = attributes[AuthorizedCallerKey]
