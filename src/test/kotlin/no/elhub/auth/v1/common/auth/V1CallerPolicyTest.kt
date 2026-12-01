package no.elhub.auth.v1.common.auth

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import no.elhub.auth.plugin.dto.AuthInfoV3
import no.elhub.auth.plugin.dto.TokenInfo
import no.elhub.auth.plugin.dto.TokenType
import no.elhub.auth.plugin.policies.token.base.authinfo.AuthInfoPolicy

class V1CallerPolicyTest : FunSpec({
    val person = AuthorizationAgent("person-1", AgentType.Person)

    fun response(
        actingType: String? = "person",
        actingId: String? = "person-1",
        originalId: String? = "person-1",
        actingOrganisationNumber: String? = "999888771",
        error: String? = null,
    ) = AuthInfoPolicy.Response(
        tokenInfo = TokenInfo(tokenStatus = "verified", tokenType = TokenType.ENDUSER),
        authInfo = AuthInfoV3(
            actingType = actingType,
            actingId = actingId,
            originalId = originalId,
            actingOrganisationNumber = actingOrganisationNumber,
            error = error,
        ),
    )

    fun delegated(originalId: String? = "person-1") =
        response(actingType = "organisation", actingId = "org-internal-id", originalId = originalId)

    test("returns the person acting for themselves") {
        resolveCaller(response()) shouldBe AuthorizedCaller(actor = person, principal = person)
    }

    test("keeps the person actor and organisation principal when delegation is verified") {
        resolveCaller(delegated()) shouldBe AuthorizedCaller(
            actor = person,
            principal = AuthorizationAgent("999888771", AgentType.Organization),
        )
    }

    test("rejects when the PDP reports an error") {
        resolveCaller(
            response(actingType = "", actingId = "", error = "Unable to verify OnBehalfOfOrganisationId for end user token"),
        ).shouldBeNull()
    }

    test("uses the verified Maskinporten sender as actor and the acting GLN as principal") {
        val response = AuthInfoPolicy.Response(
            tokenInfo = TokenInfo(tokenStatus = "verified", tokenType = TokenType.MASKINPORTEN),
            authInfo = AuthInfoV3(
                originalSenderGLN = "7080005053013",
                actingGLN = "7080005053246",
                authorizedFunctions = listOf(AuthInfoV3.AuthorizedFunction(functionCode = "SELF", functionName = "BalanceSupplier")),
            ),
        )

        resolveCaller(response) shouldBe AuthorizedCaller(
            actor = AuthorizationAgent("7080005053013", AgentType.OrganizationEntity),
            principal = AuthorizationAgent("7080005053246", AgentType.OrganizationEntity),
        )
    }

    test("uses the system identity in both fields for Elhub service calls") {
        val service = AuthorizationAgent("service-1", AgentType.System)
        val response = AuthInfoPolicy.Response(
            tokenInfo = TokenInfo(tokenStatus = "verified", tokenType = TokenType.ELHUB_SERVICE, partyId = service.id),
        )

        resolveCaller(response) shouldBe AuthorizedCaller(actor = service, principal = service)
    }

    test("rejects unknown acting types") {
        resolveCaller(response(actingType = "service")).shouldBeNull()
    }

    test("rejects when the person identity is missing") {
        resolveCaller(response(actingId = null)).shouldBeNull()
        resolveCaller(delegated(originalId = "")).shouldBeNull()
    }
})
