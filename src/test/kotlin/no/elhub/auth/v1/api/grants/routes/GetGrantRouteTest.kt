package no.elhub.auth.v1.api.grants.routes

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.accept
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.route
import io.ktor.server.testing.testApplication
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import no.elhub.auth.common.config.jsonApiContentType
import no.elhub.auth.v1.V1_GRANTS_PATH
import no.elhub.auth.v1.api.common.GrantResourceType
import no.elhub.auth.v1.api.common.assertUnsupportedQueryParameters
import no.elhub.auth.v1.api.common.response.GrantSourceTypeResponse
import no.elhub.auth.v1.api.common.setupAppWith
import no.elhub.auth.v1.api.grants.response.JsonApiGetAuthorizationGrantResponse
import no.elhub.auth.v1.common.auth.AgentType
import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.domain.AuthorizationGrant
import no.elhub.auth.v1.domain.AuthorizationGrantSourceType
import no.elhub.auth.v1.domain.AuthorizationGrantStatus
import no.elhub.auth.v1.domain.AuthorizationGrantType
import no.elhub.auth.v1.features.grants.GetGrantError
import no.elhub.auth.v1.features.grants.GetGrantHandler
import no.elhub.auth.v1.repositories.RepositoryReadError
import no.elhub.devxp.jsonapi.response.JsonApiErrorCollection
import kotlin.time.Instant
import kotlin.uuid.Uuid

class GetGrantRouteTest : FunSpec({
    val handler = mockk<GetGrantHandler>()
    val authorizedAgent = AuthorizationAgent("123456789", AgentType.OrganizationEntity)
    val principal = AuthorizationAgent("999888771", AgentType.OrganizationEntity)
    val grantedBy = AuthorizationAgent("person-1", AgentType.Person)
    val sourceId = Uuid.parse("123e4567-e89b-12d3-a456-426614174000")
    val grant = AuthorizationGrant.new(
        type = AuthorizationGrantType.Consumable,
        sourceType = AuthorizationGrantSourceType.Document,
        sourceId = sourceId,
        principal = principal,
        grantedBy = grantedBy,
        grantedTo = authorizedAgent,
        approvedBy = grantedBy,
        validFrom = Instant.parse("2026-10-01T08:00:00Z"),
        validTo = Instant.parse("2100-01-01T00:00:00Z"),
        scopes = emptyList(),
    )
    val grantId = grant.id

    beforeTest { clearMocks(handler) }

    test("GET /{id} rejects unsupported query parameters without calling the handler") {
        testApplication {
            setupAppWith(authorizedAgent) {
                route(V1_GRANTS_PATH) { route(handler) }
            }

            assertUnsupportedQueryParameters(
                client = client,
                path = "$V1_GRANTS_PATH/$grantId",
            )
            coVerify(exactly = 0) { handler(any(), any()) }
        }
    }

    test("GET /{id} returns the grant as JSON:API") {
        coEvery { handler(grantId, authorizedAgent) } returns grant

        testApplication {
            setupAppWith(authorizedAgent) {
                route(V1_GRANTS_PATH) { route(handler) }
            }

            val response = client.get("$V1_GRANTS_PATH/$grantId") { accept(jsonApiContentType) }

            response.status shouldBe HttpStatusCode.OK
            response.contentType()?.withoutParameters() shouldBe jsonApiContentType
            val body = response.body<JsonApiGetAuthorizationGrantResponse>()
            body.data.id shouldBe grantId.toString()
            body.data.type shouldBe GrantResourceType.ConsumableGrant
            body.data.attributes.status shouldBe AuthorizationGrantStatus.Active
            body.data.relationships.principal.data.id shouldBe principal.id
            body.data.relationships.grantedBy.data.id shouldBe grantedBy.id
            body.data.relationships.grantedTo.data.id shouldBe authorizedAgent.id
            body.data.relationships.approvedBy.data.id shouldBe grantedBy.id
            body.data.relationships.source.data.type shouldBe GrantSourceTypeResponse.AuthorizationDocument
            body.data.relationships.source.data.id shouldBe sourceId.toString()
            body.data.links.self shouldBe "$V1_GRANTS_PATH/$grantId"
        }
    }

    test("GET /{id} serializes a pending grant") {
        val pending = grant.copy(
            status = AuthorizationGrantStatus.Pending,
            validFrom = Instant.parse("2099-01-01T00:00:00Z"),
        )
        coEvery { handler(grantId, authorizedAgent) } returns pending

        testApplication {
            setupAppWith(authorizedAgent) {
                route(V1_GRANTS_PATH) { route(handler) }
            }

            val response = client.get("$V1_GRANTS_PATH/$grantId") { accept(jsonApiContentType) }

            response.status shouldBe HttpStatusCode.OK
            val attributes = response.body<JsonApiGetAuthorizationGrantResponse>().data.attributes
            attributes.status shouldBe AuthorizationGrantStatus.Pending
            attributes.validFrom shouldBe pending.validFrom
        }
    }

    test("GET /{id} omits validTo for a grant without an end date") {
        coEvery { handler(grantId, authorizedAgent) } returns grant.copy(type = AuthorizationGrantType.Persistent, validTo = null)

        testApplication {
            setupAppWith(authorizedAgent) {
                route(V1_GRANTS_PATH) { route(handler) }
            }

            val response = client.get("$V1_GRANTS_PATH/$grantId") { accept(jsonApiContentType) }

            response.status shouldBe HttpStatusCode.OK
            val attributes = Json.parseToJsonElement(response.bodyAsText())
                .jsonObject.getValue("data").jsonObject.getValue("attributes").jsonObject
            attributes.containsKey("validTo") shouldBe false
            attributes.containsKey("validFrom") shouldBe true
        }
    }

    listOf(
        GetGrantError.NotAuthorized() to HttpStatusCode.Forbidden,
        RepositoryReadError.NotFoundError("Missing grant") to HttpStatusCode.NotFound,
    ).forEach { (error, status) ->
        test("GET /{id} returns ${status.value} for ${error.javaClass.simpleName}") {
            coEvery { handler(grantId, authorizedAgent) } throws error

            testApplication {
                setupAppWith(authorizedAgent) {
                    route(V1_GRANTS_PATH) { route(handler) }
                }

                val response = client.get("$V1_GRANTS_PATH/$grantId") { accept(jsonApiContentType) }

                response.status shouldBe status
                response.contentType()?.withoutParameters() shouldBe jsonApiContentType
                val body = response.body<JsonApiErrorCollection>()
                body.errors.single().status shouldBe status.value.toString()
            }
        }
    }

    test("GET /{id} returns 400 for an invalid grant ID") {
        testApplication {
            setupAppWith(authorizedAgent) {
                route(V1_GRANTS_PATH) { route(handler) }
            }

            val response = client.get("$V1_GRANTS_PATH/not-a-uuid") { accept(jsonApiContentType) }

            response.status shouldBe HttpStatusCode.BadRequest
            val body = Json.decodeFromString<JsonApiErrorCollection>(response.bodyAsText())
            body.errors.single().status shouldBe "400"
            coVerify(exactly = 0) { handler(any(), any()) }
        }
    }
})
