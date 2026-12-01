package no.elhub.auth.common.documents.pdf

import eu.europa.esig.dss.enumerations.SignatureLevel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import no.elhub.auth.common.documents.pdf.dss.DssDiagnostics
import no.elhub.auth.common.documents.pdf.dss.DssReport
import no.elhub.auth.common.documents.pdf.dss.DssToken
import no.elhub.auth.common.documents.pdf.dss.IduraSimulator
import no.elhub.auth.common.documents.pdf.dss.InMemoryDssTspSource
import no.elhub.auth.common.documents.pdf.dss.OfflineDssEnvironment
import no.elhub.auth.v0.features.common.httpTestClient
import no.elhub.auth.v0.features.documents.EndUserSignatureTestHelper
import no.elhub.auth.v0.features.documents.TempBankIdCertificatesLocation
import no.elhub.auth.v0.features.documents.TestCertificateFactory
import no.elhub.auth.v0.features.documents.TestCertificateUtil
import no.elhub.auth.v0.features.documents.TestPdfSigner
import no.elhub.auth.v0.features.documents.TsaConfig
import no.elhub.auth.v0.features.documents.VaultTransitTestContainerExtension
import org.bouncycastle.asn1.x500.X500Name
import java.math.BigInteger

/**
 * Uses EU DSS (https://github.com/esig/dss) as the reference PAdES implementation to understand how
 * Elhub's validator ([ITextPdfSignatureService]) reacts to documents that a signing provider (Idura)
 * has augmented with long-term validation (LT/LTA) data, compared to documents that were tampered with.
 *
 * Flow: Elhub signs -> (Idura augments with EU DSS) -> end user signs with BankID -> Elhub validates.
 *
 * Each scenario prints a summary, and writes the PDF plus the full EU DSS reports to
 * build/dss-diagnostics/<scenario>/ (open document.pdf in Adobe or the DSS demo to compare).
 *
 * Tests marked "CURRENT BEHAVIOUR" document today's validator behaviour and are expected to change
 * when the validator is updated to accept validation data and reject later overlays.
 */
class ElhubDocumentDssValidationTest : FunSpec({
    extensions(VaultTransitTestContainerExtension)

    val tempBankIdCerts = TempBankIdCertificatesLocation.create()
    val certificateProvider = FileCertificateProvider(
        FileCertificateProviderConfig(
            TestCertificateUtil.Constants.INTERMEDIATE_CERTIFICATE_LOCATION,
            TestCertificateUtil.Constants.CERTIFICATE_LOCATION,
            tempBankIdCerts.bankIdRootCertificatesDir,
            tempBankIdCerts.bankIdRootCertificatesDir,
        )
    )
    val certFactory = TestCertificateFactory(
        bankIdRootCertificatePath = tempBankIdCerts.bankIdRootCertificatePath,
        bankIdRootPrivateKeyPath = tempBankIdCerts.bankIdRootPrivateKeyPath,
    )
    val service = ITextPdfSignatureService(
        certificateProvider,
        HashicorpVaultSignatureProvider(httpTestClient, dssTestVaultConfig()),
    )
    val unsignedPdf = this::class.java.classLoader.getResourceAsStream("unsigned.pdf")!!.readAllBytes()
    val nationalIdentityNumber = "01827535970"
    val endUser = EndUserSignatureTestHelper(certFactory = certFactory)

    // End-user (BankID) signatures are approval signatures; only Elhub certifies the document.
    fun bankIdSign(pdf: ByteArray) = endUser.sign(pdf, nationalIdentityNumber, certify = false)

    // Idura's TSA has its own root, separate from the BankID root (as in production).
    val iduraTsaRootKeys = certFactory.generateKeyPair()
    val iduraTsaRoot = certFactory.generateSelfSignedRootCertificate(
        iduraTsaRootKeys,
        X500Name("CN=Test Idura TSA Root"),
        BigInteger.valueOf(System.currentTimeMillis()),
    )
    val iduraTsaKeys = certFactory.generateKeyPair()
    val iduraTsaCertificate = certFactory.generateTsaCertificate(iduraTsaKeys, iduraTsaRootKeys, iduraTsaRoot)
    val iduraTsa = TsaConfig(iduraTsaKeys.private, iduraTsaCertificate, listOf(iduraTsaCertificate, iduraTsaRoot))

    val bankIdRoot = certFactory.trustedBankIdRootCertificate
    val dssEnvironment = OfflineDssEnvironment(
        trustedCertificates = listOf(
            certificateProvider.getElhubSigningCertificate(),
            certificateProvider.getElhubIntermediateCertificate(),
            bankIdRoot,
            iduraTsaRoot,
        ),
        crls = listOf(
            certFactory.generateCrl(bankIdRoot, certFactory.trustedBankIdRootKeyPair.private),
            certFactory.generateCrl(iduraTsaRoot, iduraTsaRootKeys.private),
        ),
    )
    val idura = IduraSimulator(dssEnvironment, InMemoryDssTspSource(iduraTsa))
    val dss = DssDiagnostics(dssEnvironment)

    fun elhubValidation(pdf: ByteArray, elhubSignedOriginal: ByteArray): Result<PdfSignatory> =
        runCatching { service.validateSignaturesAndReturnSignatory(pdf, elhubSignedOriginal) }

    fun analyse(scenario: String, pdf: ByteArray, elhubSignedOriginal: ByteArray? = null): DssReport {
        val report = dss.validate(pdf, scenario)
        println(report)
        elhubSignedOriginal?.let { original ->
            val result = elhubValidation(pdf, original).fold(
                onSuccess = { "ACCEPTED (signatory ${it.nationalIdentityNumber})" },
                onFailure = { "REJECTED (${it::class.simpleName})" },
            )
            println("Elhub validator: $result\n")
        }
        return report
    }

    fun DssReport.elhubSignature(): DssToken = signatures.single { "Signature1" in it.changesAfter!!.fieldNames }
    fun DssReport.bankIdSignature(): DssToken = signatures.single { "Signature1" !in it.changesAfter!!.fieldNames }
    fun DssReport.allPassed() = tokens.forEach { (it.indication in setOf("TOTAL_PASSED", "PASSED")) shouldBe true }
    fun DssReport.revisionContents() = revisions.map { it.contents }

    test("01 Elhub signature alone is PAdES-B-B (no timestamp or validation data)") {
        val report = analyse("01-elhub-only", service.sign(unsignedPdf))

        report.allPassed()
        report.elhubSignature().level shouldBe SignatureLevel.PAdES_BASELINE_B.name
    }

    test("02 Elhub -> BankID: accepted by EU DSS and by Elhub") {
        val elhubSigned = service.sign(unsignedPdf)
        val signed = bankIdSign(elhubSigned)
        val report = analyse("02-elhub-bankid", signed, elhubSigned)

        report.allPassed()
        report.elhubSignature().changesAfter!!.hasVisualOrUndefinedChanges shouldBe false
        elhubValidation(signed, elhubSigned).getOrThrow() shouldBe PdfSignatory(nationalIdentityNumber)
    }

    test("03 Elhub -> Idura adds LT data with EU DSS -> BankID: valid per EU DSS, rejected by Elhub") {
        val elhubSigned = service.sign(unsignedPdf)
        val extended = idura.extend(elhubSigned, SignatureLevel.PAdES_BASELINE_LT)
        val signed = bankIdSign(extended)
        val report = analyse("03-elhub-idura-lt-bankid", signed, elhubSigned)

        // EU DSS adds two revisions between the Elhub and BankID signatures: a document timestamp (-> T)
        // and a /DSS dictionary with certificates and CRLs (-> LT).
        report.revisionContents()[2] shouldContain "DocTimeStamp"
        report.revisionContents()[3] shouldContainAll listOf("DSS", "CRLs")
        report.revisionContents()[4] shouldContain "Signature"

        // EU DSS: everything valid, the Elhub signature is now LT, and the changes after it are only
        // extension (DSS/timestamp) and signature changes, nothing visual or undefined.
        report.allPassed()
        report.elhubSignature().level shouldBe SignatureLevel.PAdES_BASELINE_LT.name
        report.elhubSignature().changesAfter!!.extensionChanges.shouldNotBeEmpty()
        report.elhubSignature().changesAfter!!.hasVisualOrUndefinedChanges shouldBe false

        // CURRENT BEHAVIOUR: Elhub picks the 2nd signature field (Idura's document timestamp) as the
        // "BankID signature" and rejects it because the TSA certificate is not issued by a BankID root.
        shouldThrow<PdfValidationException.BankIdSigningCertNotFromExpectedRoot> {
            service.validateSignaturesAndReturnSignatory(signed, elhubSigned)
        }
    }

    test("04 Elhub -> BankID -> Idura adds LTA data with EU DSS: accepted by EU DSS and by Elhub") {
        val elhubSigned = service.sign(unsignedPdf)
        val signed = bankIdSign(elhubSigned)
        val extended = idura.extend(signed, SignatureLevel.PAdES_BASELINE_LTA)
        val report = analyse("04-elhub-bankid-idura-lta", extended, elhubSigned)

        report.allPassed()
        report.bankIdSignature().level shouldBe SignatureLevel.PAdES_BASELINE_LTA.name
        report.elhubSignature().changesAfter!!.hasVisualOrUndefinedChanges shouldBe false
        elhubValidation(extended, elhubSigned).getOrThrow() shouldBe PdfSignatory(nationalIdentityNumber)
    }

    test("05 Elhub -> overlay -> BankID: detected by EU DSS and rejected by Elhub") {
        val elhubSigned = service.sign(unsignedPdf)
        val signed = bankIdSign(TestPdfSigner.addVisualChangeIncremental(elhubSigned))
        val report = analyse("05-elhub-overlay-bankid", signed, elhubSigned)

        report.elhubSignature().changesAfter!!.visualDifferencePages shouldContain 1
        report.elhubSignature().changesAfter!!.undefinedChanges.shouldNotBeEmpty()
        shouldThrow<PdfValidationException.ElhubSignatureModifiedAfterSigning> {
            service.validateSignaturesAndReturnSignatory(signed, elhubSigned)
        }
    }

    test("06 Elhub -> BankID -> overlay: detected by EU DSS, but accepted by Elhub") {
        val elhubSigned = service.sign(unsignedPdf)
        val overlaid = TestPdfSigner.addVisualChangeIncremental(bankIdSign(elhubSigned))
        val report = analyse("06-elhub-bankid-overlay", overlaid, elhubSigned)

        report.bankIdSignature().changesAfter!!.visualDifferencePages shouldContain 1
        report.bankIdSignature().changesAfter!!.undefinedChanges.shouldNotBeEmpty()

        // CURRENT BEHAVIOUR (gap): revisions after the BankID signature are not inspected.
        elhubValidation(overlaid, elhubSigned).getOrThrow() shouldBe PdfSignatory(nationalIdentityNumber)
    }
})

private fun dssTestVaultConfig() = VaultConfig(
    url = "http://localhost:8200/v1/transit",
    key = "test-key",
    tokenPath = "src/test/resources/vault_token_mock.txt",
)
