package no.elhub.auth.common.documents.pdf

import eu.europa.esig.dss.enumerations.SignatureLevel
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import no.elhub.auth.common.documents.pdf.dss.DssDiagnostics
import no.elhub.auth.common.documents.pdf.dss.DssReport
import no.elhub.auth.common.documents.pdf.dss.IduraSimulator
import no.elhub.auth.common.documents.pdf.dss.InMemoryDssTspSource
import no.elhub.auth.common.documents.pdf.dss.OfflineDssEnvironment
import no.elhub.auth.common.documents.pdf.dss.TestPki
import no.elhub.auth.v0.features.documents.TestPdfSigner

/** See build/dss-diagnostics/<scenario>/ for the resulting PDFs and DSS reports. */
class ElhubDocumentDssValidationTest : FunSpec({
    fun resource(name: String) = requireNotNull(javaClass.classLoader.getResourceAsStream(name)).use { it.readBytes() }

    val pki = TestPki("01827535970")
    val service = ITextPdfSignatureService(pki, pki)
    val environment = OfflineDssEnvironment(pki.roots)
    val idura = IduraSimulator(environment, InMemoryDssTspSource(pki.tsaConfig), pki::currentCrls)
    val dss = DssDiagnostics(environment)
    val unsigned = resource("unsigned.pdf")

    fun DssReport.assertEmbeddedLevel(level: SignatureLevel, count: Int) {
        signatures.size shouldBe count
        signatures.forEach {
            it.level shouldBe level.name
            it.indication shouldBe "TOTAL_PASSED"
        }
        documentTimestamps.isNotEmpty() shouldBe true
        documentTimestamps.forEach { it.indication shouldBe "PASSED" }
        tokens.forEach { it.changesAfter!!.hasVisualOrUndefinedChanges shouldBe false }
        revocationOrigins shouldBe setOf("DSS_DICTIONARY")
    }

    test("Idura flow: extend Elhub to LT, sign with BankID, then archive both signatures at LTA") {
        val original = service.sign(unsigned)
        val lt = idura.extend(original, SignatureLevel.PAdES_BASELINE_LT)
        dss.validate(lt, "idura-before-bankid").assertEmbeddedLevel(SignatureLevel.PAdES_BASELINE_LT, 1)

        val signed = pki.bankIdSign(lt)
        val final = idura.extend(signed, SignatureLevel.PAdES_BASELINE_LTA)
        dss.validate(final, "idura-final").assertEmbeddedLevel(SignatureLevel.PAdES_BASELINE_LTA, 2)

        // Current AGM behaviour: the intervening document timestamp is selected as the BankID signer.
        shouldThrow<PdfValidationException.BankIdSigningCertNotFromExpectedRoot> {
            service.validateSignaturesAndReturnSignatory(final, original)
        }
    }

    test("control: AGM accepts when validation data is added after BankID") {
        val original = service.sign(unsigned)
        val signed = pki.bankIdSign(original)
        // B-T alone lacks revocation evidence. The following extension supplies it.
        shouldThrow<PdfValidationException.BankIdSignatureNotPadesLT> {
            service.validateSignaturesAndReturnSignatory(signed, original)
        }
        val final = idura.extend(signed, SignatureLevel.PAdES_BASELINE_LTA)
        dss.validate(final, "bankid-before-extension").assertEmbeddedLevel(SignatureLevel.PAdES_BASELINE_LTA, 2)
        service.validateSignaturesAndReturnSignatory(final, original) shouldBe PdfSignatory(pki.nationalId)
    }

    test("overlay before BankID is detected by DSS and rejected by AGM") {
        val original = service.sign(unsigned)
        val signed = pki.bankIdSign(TestPdfSigner.addVisualChangeIncremental(original))
        val report = dss.validate(signed, "overlay-before-bankid")
        report.signatures.single { "Signature1" in it.changesAfter!!.fieldNames }.changesAfter!!.visualDifferencePages shouldContain 1
        shouldThrow<PdfValidationException.ElhubSignatureModifiedAfterSigning> { service.validateSignaturesAndReturnSignatory(signed, original) }
    }

    test("overlay after BankID is detected by DSS but currently accepted by AGM") {
        val original = service.sign(unsigned)
        val lt = idura.extend(pki.bankIdSign(original), SignatureLevel.PAdES_BASELINE_LT)
        val overlaid = TestPdfSigner.addVisualChangeIncremental(lt)
        val report = dss.validate(overlaid, "overlay-after-bankid")
        report.signatures.single { "Signature2" in it.changesAfter!!.fieldNames }.changesAfter!!.visualDifferencePages shouldContain 1
        service.validateSignaturesAndReturnSignatory(overlaid, original) shouldBe PdfSignatory(pki.nationalId)
    }

    mapOf(
        "bankid-signed-signicat.pdf" to SignatureLevel.PAdES_BASELINE_LT,
        "bankid-signed-with-seal.pdf" to SignatureLevel.PAdES_BASELINE_LTA,
    ).forEach { (name, level) ->
        test("reference layout: $name") {
            // These historical certificates do not belong to the generated PKI; compare format, not trust.
            val report = DssDiagnostics(OfflineDssEnvironment(emptyList())).validate(resource(name), name.removeSuffix(".pdf"))
            report.signatures.size shouldBe 2
            report.signatures.forEach { it.level shouldBe level.name }
            report.revisions.any { "DSS" in it.contents } shouldBe true
            report.documentTimestamps.isNotEmpty() shouldBe true
        }
    }
})
