package no.elhub.auth.common.documents.pdf

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import no.elhub.auth.v0.features.common.httpTestClient
import no.elhub.auth.v0.features.documents.TestCertificateUtil.Constants
import no.elhub.auth.v0.features.documents.VaultTransitTestContainerExtension
import no.elhub.auth.v0.features.documents.localVaultConfig
import java.io.File

class LocalStoePdfTest : FunSpec({
    val mode = System.getenv("LOCAL_STOE_PDF_TEST")
    if (mode == "issue" || mode == "confirm") {
        val directory = File("build/local-stoe").also { check(it.isDirectory) }
        val seal = directory.resolve("local-seal.pem")
        val issued = directory.resolve("issued.pdf")
        val root = directory.resolve("bankid")
        val vault = HashicorpVaultSignatureProvider(httpTestClient, localVaultConfig)
        fun certificates() = FileCertificateProvider(FileCertificateProviderConfig(seal.path, seal.path, root.path, root.path))

        if (mode == "issue") {
            extensions(VaultTransitTestContainerExtension)
            test("issues a local PDF with a real Stoe preprod timestamp") {
                File(Constants.CERTIFICATE_LOCATION).copyTo(seal, overwrite = true)
                val bankIdRoot = root.resolve("bankid-preprod.pem")
                val trust = directory.resolve("issuance-roots.pem")
                trust.writeText(seal.readText().trimEnd() + "\n" + bankIdRoot.readText())
                val auth = BankIdTsaAuthorization(
                    "https://auth.current.bankid.no/auth/realms/current/protocol/openid-connect/token",
                    requireNotNull(System.getenv("BANKID_CLIENT_ID")),
                    requireNotNull(System.getenv("BANKID_CLIENT_SECRET")),
                )
                val baseline = ElhubBaselineLt.online(
                    "https://tsa-gw.preprod.esign-stoetest.cloud/v1/timestamp/token",
                    trust.path,
                    setOf("pki.esign.preprod.bankid.no"),
                    auth::authorization,
                )
                val pdf = MustachePdfGenerator(PdfGeneratorConfig("templates", true)).generate(
                    AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForPerson(
                        PdfLanguage.EN,
                        "Test Customer",
                        listOf(MeteringPointPdfContent("Test address", "123456789012345678", "123")),
                        "Test Supplier",
                        "Test Contract",
                    )
                )
                issued.writeBytes(ITextPdfSignatureService(certificates(), vault, baseline).sign(pdf))
            }
        } else {
            test("confirms a real BankID preprod signature on the locally issued PDF") {
                val validator = ITextPdfSignatureService(certificates(), vault)
                validator.validateSignaturesAndReturnSignatory(directory.resolve("bankid-signed.pdf").readBytes(), issued.readBytes()) shouldBe
                    PdfSignatory(requireNotNull(System.getenv("NATIONAL_IDENTITY_NUMBER")))
            }
        }
    }
})
