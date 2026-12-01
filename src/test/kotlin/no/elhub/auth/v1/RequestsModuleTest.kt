package no.elhub.auth.v1

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.testing.testApplication
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.mockk
import no.elhub.auth.common.config.configureAuthorization
import no.elhub.auth.common.config.configureSerialization
import no.elhub.auth.common.configureErrorHandling
import no.elhub.auth.common.integrations.ediel.EdielRedirectClient
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsService
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsService
import no.elhub.auth.v1.common.AuthorizationRulesService
import no.elhub.auth.v1.common.metrics.V1AuthorizationEventMetrics
import no.elhub.auth.v1.repositories.AgentRepository
import no.elhub.auth.v1.repositories.ExposedAgentRepository
import no.elhub.auth.v1.repositories.ExposedGrantRepository
import no.elhub.auth.v1.repositories.GrantRepository
import no.elhub.auth.v0.features.common.party.PartyService as AgentService

private const val REQUEST_ID = "123e4567-e89b-12d3-a456-426614174000"

class RequestsModuleTest : FunSpec({
    test("does not register v1 request routes when disabled") {
        testApplication {
            environment {
                config = MapApplicationConfig("v1.enabled" to "false")
            }
            application {
                requestsModule()
            }

            client.post(V1_REQUESTS_PATH).status shouldBe HttpStatusCode.NotFound
            client.get("$V1_REQUESTS_PATH/$REQUEST_ID").status shouldBe HttpStatusCode.NotFound
            client.get(V1_REQUESTS_PATH).status shouldBe HttpStatusCode.NotFound
            client.patch("$V1_REQUESTS_PATH/$REQUEST_ID").status shouldBe HttpStatusCode.NotFound
        }
    }

    listOf("", "/$REQUEST_ID").forEach { path ->
        test("registers the protected GET $V1_REQUESTS_PATH$path route when v1 is enabled") {
            testApplication {
                environment {
                    config = MapApplicationConfig(
                        "v1.enabled" to "true",
                        "pdp.baseUrl" to "http://localhost/pdp",
                    )
                }
                application {
                    configureSerialization()
                    configureErrorHandling()
                    configureAuthorization()
                    dependencies {
                        provide<AgentService> { mockk<AgentService>() }
                        provide<EdielRedirectClient> { mockk<EdielRedirectClient>() }
                        provide<MeteringPointsService> { mockk<MeteringPointsService>() }
                        provide<OrganisationsService> { mockk<OrganisationsService>() }
                        provide<AgentRepository> { ExposedAgentRepository() }
                        provide<AuthorizationRulesService> { mockk<AuthorizationRulesService>() }
                        provide<V1AuthorizationEventMetrics> { V1AuthorizationEventMetrics(SimpleMeterRegistry()) }
                        provide<GrantRepository> { ExposedGrantRepository(resolve()) }
                    }
                    requestsModule()
                }

                client.get("$V1_REQUESTS_PATH$path").status shouldBe HttpStatusCode.Unauthorized
            }
        }
    }

    test("registers the protected PATCH $V1_REQUESTS_PATH/{id} route when v1 is enabled") {
        testApplication {
            environment {
                config = MapApplicationConfig(
                    "v1.enabled" to "true",
                    "pdp.baseUrl" to "http://localhost/pdp",
                )
            }
            application {
                configureSerialization()
                configureErrorHandling()
                configureAuthorization()
                dependencies {
                    provide<AgentService> { mockk<AgentService>() }
                    provide<EdielRedirectClient> { mockk<EdielRedirectClient>() }
                    provide<MeteringPointsService> { mockk<MeteringPointsService>() }
                    provide<OrganisationsService> { mockk<OrganisationsService>() }
                    provide<AgentRepository> { ExposedAgentRepository() }
                    provide<AuthorizationRulesService> { mockk<AuthorizationRulesService>() }
                    provide<V1AuthorizationEventMetrics> { V1AuthorizationEventMetrics(SimpleMeterRegistry()) }
                    provide<GrantRepository> { ExposedGrantRepository(resolve()) }
                }
                requestsModule()
            }

            client.patch("$V1_REQUESTS_PATH/$REQUEST_ID").status shouldBe HttpStatusCode.Unauthorized
        }
    }

    test("registers the protected POST $V1_REQUESTS_PATH route when v1 is enabled") {
        testApplication {
            environment {
                config = MapApplicationConfig(
                    "v1.enabled" to "true",
                    "pdp.baseUrl" to "http://localhost/pdp",
                )
            }
            application {
                configureSerialization()
                configureErrorHandling()
                configureAuthorization()
                dependencies {
                    provide<AgentService> { mockk<AgentService>() }
                    provide<EdielRedirectClient> { mockk<EdielRedirectClient>() }
                    provide<MeteringPointsService> { mockk<MeteringPointsService>() }
                    provide<OrganisationsService> { mockk<OrganisationsService>() }
                    provide<AgentRepository> { ExposedAgentRepository() }
                    provide<AuthorizationRulesService> { mockk<AuthorizationRulesService>() }
                    provide<V1AuthorizationEventMetrics> { V1AuthorizationEventMetrics(SimpleMeterRegistry()) }
                    provide<GrantRepository> { ExposedGrantRepository(resolve()) }
                }
                requestsModule()
            }

            client.post(V1_REQUESTS_PATH).status shouldBe HttpStatusCode.Unauthorized
        }
    }
})
