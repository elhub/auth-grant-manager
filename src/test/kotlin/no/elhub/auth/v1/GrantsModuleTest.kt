package no.elhub.auth.v1

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.client.request.accept
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.install
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import no.elhub.auth.common.ApiHeaders
import no.elhub.auth.common.auth.AUTHINFO_POLICY_ROUTE
import no.elhub.auth.common.config.ResolveAuthorizationHeaders
import no.elhub.auth.common.config.configureAuthorization
import no.elhub.auth.common.config.configureLogging
import no.elhub.auth.common.config.configureRequestTracing
import no.elhub.auth.common.config.configureSerialization
import no.elhub.auth.common.config.jsonApiContentType
import no.elhub.auth.common.configureErrorHandling
import no.elhub.auth.v1.common.auth.AgentType
import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.domain.AuthorizationGrant
import no.elhub.auth.v1.domain.AuthorizationGrantSourceType
import no.elhub.auth.v1.domain.AuthorizationGrantStatus
import no.elhub.auth.v1.domain.AuthorizationGrantType
import no.elhub.auth.v1.repositories.GrantRepository
import org.slf4j.LoggerFactory
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.time.Instant
import kotlin.uuid.Uuid

class GrantsModuleTest : FunSpec({
    val delegatedAuthInfo =
        """{"actingId":"organisation-1","actingType":"organisation","originalId":"person-1","actingOrganisationNumber":"999888771"}"""

    test("PATCH system can exhaust a grant") {
        GrantPatchFixture(tokenType = "elhub-service", authInfo = "null").use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Exhausted)

            response.status shouldBe HttpStatusCode.OK
            response.assertGrant(fixture.grant.id, AuthorizationGrantStatus.Exhausted)
            fixture.pdpInput().getValue("token").jsonPrimitive.content shouldBe "test-token"
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 1) {
                fixture.repository.update(
                    fixture.grant.id,
                    AuthorizationGrantStatus.Exhausted,
                    AuthorizationAgent("system-1", AgentType.System),
                    AuthorizationAgent("system-1", AgentType.System),
                )
            }
        }
    }

    test("PATCH system cannot revoke a grant") {
        GrantPatchFixture(tokenType = "elhub-service", authInfo = "null").use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked)

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 0) { fixture.repository.find(any()) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH delegated ENDUSER can revoke as the organisation principal") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = delegatedAuthInfo,
            principal = AuthorizationAgent("999888771", AgentType.Organization),
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked, onBehalfOfOrganisation = "999888771")

            response.status shouldBe HttpStatusCode.OK
            response.assertGrant(fixture.grant.id, AuthorizationGrantStatus.Revoked)
            fixture.requestLog() shouldStartWith "actor=Person:person-1 principal=Organization:999888771 status=200 "
            val input = fixture.pdpInput()
            input.getValue("token").jsonPrimitive.content shouldBe "test-token"
            input.getValue("payload").jsonObject.getValue("OnBehalfOfOrganisationId").jsonPrimitive.content shouldBe "999888771"
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 1) {
                fixture.repository.update(
                    fixture.grant.id,
                    AuthorizationGrantStatus.Revoked,
                    fixture.grant.principal,
                    AuthorizationAgent("person-1", AgentType.Person),
                )
            }
        }
    }

    test("PATCH delegated ENDUSER with missing originalId cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = """{"actingId":"organisation-1","actingType":"organisation","actingOrganisationNumber":"999888771"}""",
            principal = AuthorizationAgent("999888771", AgentType.Organization),
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked, onBehalfOfOrganisation = "999888771")

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH delegated ENDUSER with blank originalId cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = """{"actingId":"organisation-1","actingType":"organisation","originalId":" ","actingOrganisationNumber":"999888771"}""",
            principal = AuthorizationAgent("999888771", AgentType.Organization),
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked, onBehalfOfOrganisation = "999888771")

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH unrelated organisation cannot revoke even when originalId matches the person principal") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = delegatedAuthInfo,
            principal = AuthorizationAgent("person-1", AgentType.Person),
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked, onBehalfOfOrganisation = "999888771")

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH delegated ENDUSER cannot exhaust a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = delegatedAuthInfo,
            principal = AuthorizationAgent("999888771", AgentType.Organization),
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Exhausted, onBehalfOfOrganisation = "999888771")

            response.status shouldBe HttpStatusCode.Forbidden
            val input = fixture.pdpInput()
            input.getValue("token").jsonPrimitive.content shouldBe "test-token"
            input.getValue("payload").jsonObject.getValue("OnBehalfOfOrganisationId").jsonPrimitive.content shouldBe "999888771"
            coVerify(exactly = 0) { fixture.repository.find(any()) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH unrelated person cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = """{"actingId":"unrelated-person","actingType":"person","originalId":"unrelated-person"}""",
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked)

            response.status shouldBe HttpStatusCode.Forbidden
            fixture.pdpInput().getValue("token").jsonPrimitive.content shouldBe "test-token"
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH grantedBy alone cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = """{"actingId":"grantedBy-person","actingType":"person","originalId":"grantor-person"}""",
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked)

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH principal can revoke a grant") {
        GrantPatchFixture(
            tokenType = "enduser",
            authInfo = """{"actingId":"person-2","actingType":"person","originalId":"person-2"}""",
        ).use { fixture ->
            val response = fixture.patch(AuthorizationGrantStatus.Revoked)

            response.status shouldBe HttpStatusCode.OK
            response.assertGrant(fixture.grant.id, AuthorizationGrantStatus.Revoked)
            coVerify(exactly = 1) {
                fixture.repository.update(
                    fixture.grant.id,
                    AuthorizationGrantStatus.Revoked,
                    fixture.grant.principal,
                    AuthorizationAgent("person-2", AgentType.Person),
                )
            }
        }
    }

    test("PATCH Maskinporten can revoke using PDP actingGLN matching grantedTo rather than sender") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{
                "originalSenderGLN":"7080005053013",
                "actingGLN":"7080005053246",
                "authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}]
            }""",
            partyId = "999888777",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Revoked,
                senderGln = "7080005053013",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.OK
            response.assertGrant(fixture.grant.id, AuthorizationGrantStatus.Revoked)
            val input = fixture.pdpInput()
            input.getValue("token").jsonPrimitive.content shouldBe "test-token"
            val payload = input.getValue("payload").jsonObject
            payload.getValue("SenderGLN").jsonPrimitive.content shouldBe "7080005053013"
            payload.getValue("OnBehalfOfGLN").jsonPrimitive.content shouldBe "7080005053246"
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 1) {
                fixture.repository.update(
                    fixture.grant.id,
                    AuthorizationGrantStatus.Revoked,
                    fixture.grant.grantedTo,
                    AuthorizationAgent("7080005053013", AgentType.OrganizationEntity),
                )
            }
        }
    }

    test("PATCH Maskinporten with missing originalSenderGLN cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{"actingGLN":"7080005053246","authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}]}""",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Revoked,
                senderGln = "7080005053013",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH Maskinporten with blank originalSenderGLN cannot revoke a grant") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{
                "originalSenderGLN":" ",
                "actingGLN":"7080005053246",
                "authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}]
            }""",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Revoked,
                senderGln = "7080005053013",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH unrelated Maskinporten actingGLN cannot revoke even when headers match grantedTo") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{
                "originalSenderGLN":"7080005053246",
                "actingGLN":"7080005053013",
                "authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}]
            }""",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Revoked,
                senderGln = "7080005053246",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.Forbidden
            coVerify(exactly = 1) { fixture.repository.find(fixture.grant.id) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH Maskinporten with PDP inputFailed cannot revoke even with matching actingGLN") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{
                "actingGLN":"7080005053246",
                "authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}],
                "inputFailed":"invalid input"
            }""",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Revoked,
                senderGln = "7080005053013",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.Forbidden
            val requestLog = fixture.requestLog()
            requestLog shouldNotContain "actor="
            requestLog shouldNotContain "principal="
            coVerify(exactly = 0) { fixture.repository.find(any()) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }

    test("PATCH Maskinporten cannot exhaust a grant even with matching actingGLN") {
        GrantPatchFixture(
            tokenType = "maskinporten",
            authInfo = """{
                "originalSenderGLN":"7080005053013",
                "actingGLN":"7080005053246",
                "authorizedFunctions":[{"functionCode":"SELF","functionName":"BalanceSupplier"}]
            }""",
        ).use { fixture ->
            val response = fixture.patch(
                AuthorizationGrantStatus.Exhausted,
                senderGln = "7080005053013",
                onBehalfOfGln = "7080005053246",
            )

            response.status shouldBe HttpStatusCode.Forbidden
            fixture.pdpInput().getValue("token").jsonPrimitive.content shouldBe "test-token"
            coVerify(exactly = 0) { fixture.repository.find(any()) }
            coVerify(exactly = 0) { fixture.repository.update(any(), any(), any(), any()) }
        }
    }
})

private class GrantPatchFixture(
    tokenType: String,
    authInfo: String,
    principal: AuthorizationAgent = AuthorizationAgent("person-2", AgentType.Person),
    partyId: String? = "system-1",
) : AutoCloseable {
    val repository = mockk<GrantRepository>()
    val grant = AuthorizationGrant.new(
        type = AuthorizationGrantType.Consumable,
        sourceType = AuthorizationGrantSourceType.Request,
        sourceId = Uuid.random(),
        principal = principal,
        grantedBy = AuthorizationAgent("grantedBy-person", AgentType.Person),
        grantedTo = AuthorizationAgent("7080005053246", AgentType.OrganizationEntity),
        approvedBy = AuthorizationAgent("person-2", AgentType.Person),
        validFrom = Instant.parse("2026-10-01T08:00:00Z"),
        validTo = Instant.parse("2100-01-01T00:00:00Z"),
        scopes = emptyList(),
    )
    private val pdpRequest = CompletableFuture<String>()
    private val pdp = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val requestLogger = LoggerFactory.getLogger("${GrantsModuleTest::class.qualifiedName}.${grant.id}") as Logger
    private val requestLogs = ListAppender<ILoggingEvent>()

    init {
        requestLogs.start()
        requestLogger.addAppender(requestLogs)
        coEvery { repository.find(grant.id) } returns grant
        coEvery { repository.update(grant.id, any(), any(), any()) } answers { grant.copy(status = secondArg()) }
        pdp.createContext(AUTHINFO_POLICY_ROUTE) { exchange ->
            exchange.use {
                val body = exchange.requestBody.bufferedReader().use { it.readText() }
                if (exchange.requestMethod == "POST" && exchange.requestURI.path == AUTHINFO_POLICY_ROUTE) {
                    pdpRequest.complete(body)
                } else {
                    pdpRequest.completeExceptionally(AssertionError("Unexpected PDP request: ${exchange.requestURI}"))
                }
                val response =
                    """{"result":{"tokenInfo":{"partyId":${JsonPrimitive(partyId)},"tokenStatus":"verified","tokenType":"$tokenType"},"authInfo":$authInfo}}"""
                        .toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, response.size.toLong())
                exchange.responseBody.use { it.write(response) }
            }
        }
        pdp.start()
    }

    fun patch(
        status: AuthorizationGrantStatus,
        onBehalfOfOrganisation: String? = null,
        senderGln: String? = null,
        onBehalfOfGln: String? = null,
    ): GrantPatchResponse {
        lateinit var result: GrantPatchResponse
        testApplication {
            environment {
                log = requestLogger
                config = MapApplicationConfig(
                    "v1.enabled" to "true",
                    "pdp.baseUrl" to "http://127.0.0.1:${pdp.address.port}",
                )
            }
            application {
                install(ResolveAuthorizationHeaders)
                configureRequestTracing()
                configureLogging()
                configureSerialization()
                configureErrorHandling()
                configureAuthorization()
                dependencies {
                    provide<GrantRepository> { repository }
                }
                grantsModule()
            }

            val response = client.patch("$V1_GRANTS_PATH/${grant.id}") {
                bearerAuth("test-token")
                if (onBehalfOfOrganisation != null) {
                    header(ApiHeaders.ON_BEHALF_OF_ORGANISATION, onBehalfOfOrganisation)
                }
                if (senderGln != null) {
                    header(ApiHeaders.ELHUB_SENDER_GLN, senderGln)
                }
                if (onBehalfOfGln != null) {
                    header(ApiHeaders.ELHUB_ON_BEHALF_OF_GLN, onBehalfOfGln)
                }
                accept(jsonApiContentType)
                contentType(jsonApiContentType)
                setBody("""{"data":{"id":"${grant.id}","type":"ConsumableGrant","attributes":{"status":"$status"}}}""")
            }

            result = GrantPatchResponse(response.status, Json.parseToJsonElement(response.bodyAsText()).jsonObject)
        }
        return result
    }

    fun pdpInput(): JsonObject =
        Json.parseToJsonElement(pdpRequest.get(5, TimeUnit.SECONDS)).jsonObject.getValue("input").jsonObject

    fun requestLog(): String = requestLogs.list.single {
        it.formattedMessage.contains("method=PATCH uri=$V1_GRANTS_PATH/${grant.id} ")
    }.formattedMessage

    override fun close() {
        pdp.stop(0)
        requestLogger.detachAppender(requestLogs)
        requestLogs.stop()
    }
}

private data class GrantPatchResponse(val status: HttpStatusCode, val body: JsonObject) {
    fun assertGrant(id: Uuid, status: AuthorizationGrantStatus) {
        val data = body.getValue("data").jsonObject
        data.getValue("id").jsonPrimitive.content shouldBe id.toString()
        data.getValue("attributes").jsonObject.getValue("status").jsonPrimitive.content shouldBe status.name
    }
}
