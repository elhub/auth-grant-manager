package no.elhub.auth.v0

import io.ktor.server.config.MapApplicationConfig
import io.ktor.server.testing.TestApplication
import no.elhub.auth.v0.features.documents.TestCertificateUtil
import no.elhub.auth.v0.features.documents.stubElhubBaselineLt
import no.elhub.auth.v0.module
import no.elhub.auth.common.api.openapi.module as openapiModule
import no.elhub.auth.v0.features.documents.module as documentsModule
import no.elhub.auth.v0.features.grants.module as grantsModule
import no.elhub.auth.v0.features.requests.module as requestsModule

fun defaultTestApplication(): TestApplication = TestApplication {
    application {
        stubElhubBaselineLt()
        module()
        documentsModule()
        grantsModule()
        openapiModule()
        requestsModule()
    }

    environment {
        config = MapApplicationConfig(
            "ktor.database.username" to "app",
            "ktor.database.password" to "app",
            "ktor.database.url" to "jdbc:postgresql://localhost:5432/auth",
            "ktor.database.driverClass" to "org.postgresql.Driver",
            "pdfGenerator.mustacheResourcePath" to "templates",
            "pdfGenerator.useTestPdfNotice" to "true",
            "pdfSigner.vault.url" to "http://localhost:8200/v1/transit",
            "pdfSigner.vault.tokenPath" to "src/test/resources/vault_token_mock.txt",
            "pdfSigner.vault.key" to "test-key",
            "pdfSigner.certificate.signing" to TestCertificateUtil.Constants.CERTIFICATE_LOCATION,
            "pdfSigner.certificate.intermediate" to TestCertificateUtil.Constants.CERTIFICATE_LOCATION,
            "pdfSigner.certificate.bankIdRootDir" to TestCertificateUtil.Constants.BANKID_ROOT_CERTIFICATES_DIR,
            "pdfSigner.certificate.tsaRootDir" to TestCertificateUtil.Constants.TSA_ROOT_CERTIFICATES_DIR,
        )
    }
}
