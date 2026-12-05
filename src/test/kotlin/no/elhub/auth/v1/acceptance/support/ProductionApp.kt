package no.elhub.auth.v1.acceptance.support

import io.ktor.client.HttpClient
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.config.mergeWith
import io.ktor.server.config.yaml.YamlConfig
import io.ktor.server.testing.TestApplication

/**
 * Starts the application exactly as `EngineMain` does in a deployed environment:
 * the real `application.yaml`, with the real `ktor.application.modules` list and real dependency wiring.
 *
 * Environment variables are passed as system properties. The test signing PKI supplies timestamp
 * and revocation evidence in memory; the production PDF signing and confirmation paths are unchanged.
 */
class ProductionApp private constructor(
    private val app: TestApplication,
    private val previousProperties: Map<String, String?>,
) {
    val client: HttpClient = app.createClient {
        defaultRequest { headers.append(HttpHeaders.UserAgent, "auth-grant-manager-acceptance-test") }
        expectSuccess = false
    }

    suspend fun stop() {
        try {
            app.stop()
        } finally {
            previousProperties.forEach { (name, value) ->
                if (value == null) System.clearProperty(name) else System.setProperty(name, value)
            }
        }
    }

    companion object {
        suspend fun start(): ProductionApp {
            val variables = AcceptanceTestInfrastructure.environmentVariables
            val previous = variables.keys.associateWith(System::getProperty)
            try {
                variables.forEach { (name, value) -> System.setProperty(name, value) }
                val yaml = checkNotNull(YamlConfig("application.yaml")) { "application.yaml not found on the classpath" }
                val moduleKey = "ktor.application.modules"
                val modules = yaml.property(moduleKey).getList().toMutableList()
                modules.add(
                    modules.indexOf("no.elhub.auth.v0.features.documents.ModuleKt.module"),
                    "no.elhub.auth.v0.features.documents.TestElhubBaselineLtKt.stubElhubBaselineLt",
                )
                val config = yaml.mergeWith(
                    MapApplicationConfig().apply {
                        put(moduleKey, modules)
                    }
                )
                val app = TestApplication { environment { this.config = config } }
                try {
                    app.start()
                } catch (failure: Throwable) {
                    app.stop()
                    throw failure
                }
                return ProductionApp(app, previous)
            } catch (failure: Throwable) {
                previous.forEach { (name, value) ->
                    if (value == null) System.clearProperty(name) else System.setProperty(name, value)
                }
                throw failure
            }
        }
    }
}
