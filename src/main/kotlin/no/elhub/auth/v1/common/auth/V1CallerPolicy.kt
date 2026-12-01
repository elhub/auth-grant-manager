package no.elhub.auth.v1.common.auth

import no.elhub.auth.common.auth.AUTHINFO_POLICY_ROUTE
import no.elhub.auth.common.auth.resolveAuthorizedParty
import no.elhub.auth.plugin.policies.token.base.authinfo.AuthInfoPolicy
import no.elhub.auth.plugin.policies.token.core.TokenPolicy

internal object V1CallerPolicy : TokenPolicy<AuthInfoPolicy.Request, AuthInfoPolicy.Response>(
    key = "token.authinfo.v1",
    route = AUTHINFO_POLICY_ROUTE,
) {
    override val requestSerializer = AuthInfoPolicy.Request.serializer()
    override val responsePayloadSerializer = AuthInfoPolicy.Response.serializer()
}

internal fun resolveCaller(response: AuthInfoPolicy.Response): AuthorizedCaller? {
    val principal = resolveAuthorizedParty(response) ?: return null
    val actor = when (principal.type) {
        AgentType.Person, AgentType.System -> principal

        AgentType.Organization -> {
            val personId = response.authInfo?.originalId?.takeIf { it.isNotBlank() } ?: return null
            AuthorizationAgent(personId, AgentType.Person)
        }

        AgentType.OrganizationEntity -> {
            val senderGln = response.authInfo?.originalSenderGLN?.takeIf { it.isNotBlank() } ?: return null
            AuthorizationAgent(senderGln, AgentType.OrganizationEntity)
        }
    }

    return AuthorizedCaller(actor = actor, principal = principal)
}
