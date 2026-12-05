package no.elhub.auth.common.documents.pdf

import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfName
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.signatures.ICrlClient
import com.itextpdf.signatures.ITSAClient
import com.itextpdf.signatures.SignatureUtil
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import no.elhub.auth.v0.features.documents.EndUserSignatureTestHelper
import no.elhub.auth.v0.features.documents.InMemoryTsaClient
import no.elhub.auth.v0.features.documents.TestCertificateFactory
import no.elhub.auth.v0.features.documents.TestPdfSigner
import no.elhub.auth.v0.features.documents.TsaConfig
import java.io.IOException
import java.security.Signature

class ElhubBaselineLtTest : FunSpec({
    val certs = TestCertificateFactory()
    val bankId = EndUserSignatureTestHelper(certFactory = certs)
    val rootKey = certs.generateKeyPair()
    val root = certs.generateSelfSignedRootCertificate(rootKey, certs.trustedBankIdRootCertificate)
    val intermediateKey = certs.generateKeyPair()
    val intermediate = certs.generateIntermediateCertificate(intermediateKey, rootKey, root)
    val sealKey = certs.generateKeyPair()
    val seal = certs.generateLeafCertificateWithoutNationalId(sealKey, intermediateKey, intermediate)
    val tsaRootKey = certs.generateKeyPair()
    val tsaRoot = certs.generateSelfSignedRootCertificate(tsaRootKey, intermediate)
    val tsaKey = certs.generateKeyPair()
    val tsa = certs.generateTsaCertificate(tsaKey, tsaRootKey, tsaRoot)
    val tsaConfig = TsaConfig(tsaKey.private, tsa, listOf(tsa, tsaRoot))
    val trustAnchors = listOf(root, tsaRoot)
    val certificateProvider = object : CertificateProvider {
        override fun getElhubSigningCertificate() = seal
        override fun getElhubIntermediateCertificate() = intermediate
        override fun getBankIdRootCertificates() = listOf(certs.trustedBankIdRootCertificate)
        override fun getTsaRootCertificates() = getBankIdRootCertificates()
    }
    val signatureProvider = object : SignatureProvider {
        override suspend fun fetchSignature(digest: ByteArray): ByteArray = Signature.getInstance("SHA256withRSA").run {
            initSign(sealKey.private)
            update(digest)
            sign()
        }
    }
    val rootCrl = certs.generateCrl(root, rootKey.private)
    val intermediateCrl = certs.generateCrl(intermediate, intermediateKey.private)
    val tsaCrl = certs.generateCrl(tsaRoot, tsaRootKey.private)
    val crlClient = ICrlClient { cert, _ ->
        when (cert) {
            seal -> listOf(intermediateCrl.encoded)
            intermediate -> listOf(rootCrl.encoded)
            tsa -> listOf(tsaCrl.encoded)
            else -> emptyList()
        }
    }
    val baselineLt = ElhubBaselineLt({ InMemoryTsaClient(tsaConfig) }, trustAnchors, null, crlClient)
    val service = ITextPdfSignatureService(certificateProvider, signatureProvider, baselineLt)
    val unsigned = this::class.java.classLoader.getResourceAsStream("unsigned.pdf")!!.use { it.readBytes() }
    val nationalId = "01827535970"

    test("issues an Elhub B-LT seal and accepts the BankID signature on it") {
        val generated = MustachePdfGenerator(PdfGeneratorConfig("templates", false)).generate(
            AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForPerson(
                PdfLanguage.EN,
                "Test Customer",
                listOf(MeteringPointPdfContent("Test address", "123456789012345678", "123")),
                "Test Supplier",
                "Test Contract",
            )
        )
        val issued = service.sign(generated)
        PdfDocument(PdfReader(issued.inputStream())).use { document ->
            val signatures = SignatureUtil(document)
            val sealSignature = signatures.readSignatureData(signatures.signatureNames.single())
            sealSignature.verifySignatureIntegrityAndAuthenticity() shouldBe true
            sealSignature.verifyTimestampImprint() shouldBe true
            val dss = document.catalog.pdfObject.getAsDictionary(PdfName.DSS).shouldNotBeNull()
            dss.getAsArray(PdfName.Certs).shouldNotBeNull()
            dss.getAsArray(PdfName.CRLs).size() shouldBe 3
        }
        val completed = bankId.sign(issued, nationalId)
        service.validateSignaturesAndReturnSignatory(completed, issued) shouldBe PdfSignatory(nationalId)
    }

    test("still accepts a BankID signature on an Elhub B-B seal") {
        val issued = TestPdfSigner.signWithChain(unsigned, listOf(seal, intermediate), sealKey.private, TestPdfSigner.SigningProfile.BASELINE_B)
        val validator = ITextPdfSignatureService(certificateProvider, signatureProvider)
        validator.validateSignaturesAndReturnSignatory(bankId.sign(issued, nationalId), issued) shouldBe PdfSignatory(nationalId)
    }

    test("cannot issue a seal without B-LT configuration") {
        shouldThrow<IllegalStateException> {
            ITextPdfSignatureService(certificateProvider, signatureProvider).sign(unsigned)
        }.message shouldBe "Elhub B-LT configuration is required for signing"
    }

    test("does not count the Elhub DSS as revocation evidence for BankID") {
        val issued = service.sign(unsigned)
        val completed = bankId.sign(issued, nationalId, signingProfile = TestPdfSigner.SigningProfile.BASELINE_T)

        shouldThrow<PdfValidationException.BankIdSignatureNotPadesLT> {
            service.validateSignaturesAndReturnSignatory(completed, issued)
        }
    }

    test("rejects an added page between issuance and BankID signing of a B-LT PDF") {
        val issued = service.sign(unsigned)
        val modified = TestPdfSigner.addPageIncremental(issued)

        shouldThrow<PdfValidationException.ElhubSignatureModifiedAfterSigning> {
            service.validateSignaturesAndReturnSignatory(bankId.sign(modified, nationalId), issued)
        }
    }

    test("fails issuance if the TSA certificate revocation evidence is missing") {
        val incomplete = ElhubBaselineLt(
            { InMemoryTsaClient(tsaConfig) },
            trustAnchors,
            null,
            ICrlClient { cert, url -> if (cert == tsa) emptyList() else crlClient.getEncoded(cert, url) },
        )

        shouldThrow<PdfSigningException.AddSignatureToSignatureError> {
            ITextPdfSignatureService(certificateProvider, signatureProvider, incomplete).sign(unsigned)
        }
    }

    test("fails issuance rather than falling back to B-B when the TSA is unavailable") {
        val unavailable = ElhubBaselineLt(
            {
                object : ITSAClient by InMemoryTsaClient(tsaConfig) {
                    override fun getTimeStampToken(imprint: ByteArray): ByteArray = throw IOException("TSA unavailable")
                }
            },
            trustAnchors,
            null,
            crlClient,
        )

        shouldThrow<PdfSigningException.AddSignatureToSignatureError> {
            ITextPdfSignatureService(certificateProvider, signatureProvider, unavailable).sign(unsigned)
        }
    }
})
