package no.elhub.auth.common.documents.pdf

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.string.shouldContain
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.testing.TestApplication

class PdfModuleTest : FunSpec({
    val settings = mapOf(
        "tsaUrl" to ("ELHUB_SIGNING_TSA_URL" to "https://tsa.example.test"),
        "trustCertificates" to ("ELHUB_SIGNING_LT_TRUST_CERTIFICATES" to "/test/trust.pem"),
        "evidenceHosts" to ("ELHUB_SIGNING_LT_EVIDENCE_HOSTS" to "pki.example.test"),
        "tokenUrl" to ("ELHUB_SIGNING_TSA_TOKEN_URL" to "https://oidc.example.test/token"),
        "clientId" to ("ELHUB_SIGNING_TSA_CLIENT_ID" to "test-client"),
        "clientSecret" to ("ELHUB_SIGNING_TSA_CLIENT_SECRET" to "test-secret"),
    )
    for ((missing, setting) in settings) {
        test("requires ${setting.first} for Elhub signing") {
            val app = TestApplication {
                environment {
                    config = MapApplicationConfig().apply {
                        for ((key, value) in settings) {
                            if (key != missing) put("pdfSigner.baselineLt.$key", value.second)
                        }
                    }
                }
                application {
                    val config = environment.config
                    dependencies { provide<ApplicationConfig> { config } }
                    pdfModule()
                    val lt: ElhubBaselineLt by dependencies
                    lt.tsaClient()
                }
            }
            try {
                val error = shouldThrowAny { app.start() }
                generateSequence(error) { it.cause }.joinToString { it.message.orEmpty() } shouldContain setting.first
            } finally {
                runCatching { app.stop() }
            }
        }
    }
})
