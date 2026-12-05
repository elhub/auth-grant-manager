package no.elhub.auth.common.documents.pdf

import io.ktor.server.application.Application
import io.ktor.server.config.ApplicationConfig
import io.ktor.server.plugins.di.dependencies

fun Application.pdfModule() {
    dependencies {
        provide<FileCertificateProviderConfig> {
            val cfg = resolve<ApplicationConfig>().config("pdfSigner.certificate")
            FileCertificateProviderConfig(
                pathToIntermSigningCertificate = cfg.property("intermediate").getString(),
                pathToSigningCertificate = cfg.property("signing").getString(),
                pathToBankIdRootCertificatesDir = cfg.property("bankIdRootDir").getString(),
                pathToTsaRootCertificatesDir = cfg.property("tsaRootDir").getString(),
            )
        }
        provide<CertificateProvider> { FileCertificateProvider(resolve()) }
        provide<VaultConfig> {
            val cfg = resolve<ApplicationConfig>().config("pdfSigner.vault")
            VaultConfig(
                url = cfg.property("url").getString(),
                key = cfg.property("key").getString(),
                tokenPath = cfg.property("tokenPath").getString(),
            )
        }
        provide<SignatureProvider> {
            HashicorpVaultSignatureProvider(
                client = resolve("commonHttpClient"),
                cfg = resolve()
            )
        }
        provide<PdfGeneratorConfig> {
            val cfg = resolve<ApplicationConfig>().config("pdfGenerator")
            PdfGeneratorConfig(
                mustacheResourcePath = cfg.property("mustacheResourcePath").getString(),
                useTestPdfNotice = cfg.property("useTestPdfNotice").getString().toBoolean(),
            )
        }
        provide<PdfGenerator> { MustachePdfGenerator(resolve()) }
        provide<ElhubBaselineLt> {
            val config = resolve<ApplicationConfig>()
            val tsaUrl = config.requiredLtSetting("tsaUrl", "ELHUB_SIGNING_TSA_URL")
            val trustPath = config.requiredLtSetting("trustCertificates", "ELHUB_SIGNING_LT_TRUST_CERTIFICATES")
            val hosts = config.requiredLtSetting("evidenceHosts", "ELHUB_SIGNING_LT_EVIDENCE_HOSTS")
                .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            require(hosts.isNotEmpty()) { "ELHUB_SIGNING_LT_EVIDENCE_HOSTS must contain at least one hostname" }
            val auth = BankIdTsaAuthorization(
                config.requiredLtSetting("tokenUrl", "ELHUB_SIGNING_TSA_TOKEN_URL"),
                config.requiredLtSetting("clientId", "ELHUB_SIGNING_TSA_CLIENT_ID"),
                config.requiredLtSetting("clientSecret", "ELHUB_SIGNING_TSA_CLIENT_SECRET"),
            )
            ElhubBaselineLt.online(tsaUrl, trustPath, hosts, auth::authorization)
        }
        provide<PdfSigner> { ITextPdfSignatureService(resolve(), resolve(), resolve<ElhubBaselineLt>()) }
        provide<PdfSignatureValidator> { ITextPdfSignatureService(resolve(), resolve()) }
    }
}

private fun ApplicationConfig.requiredLtSetting(key: String, variable: String): String =
    requireNotNull(propertyOrNull("pdfSigner.baselineLt.$key")?.getString()?.trim()?.takeIf { it.isNotEmpty() }) {
        "$variable is required for Elhub B-LT issuance"
    }
