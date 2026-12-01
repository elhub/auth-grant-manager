package no.elhub.auth.common.documents.pdf.dss

import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.PdfRevisionsReader
import eu.europa.esig.dss.diagnostic.PDFRevisionWrapper
import eu.europa.esig.dss.diagnostic.jaxb.XmlObjectModification
import eu.europa.esig.dss.model.InMemoryDocument
import eu.europa.esig.dss.pades.validation.PDFDocumentValidator
import eu.europa.esig.dss.validation.reports.Reports
import java.io.File

/**
 * Runs the EU DSS PAdES validator on a PDF and condenses the result into something readable:
 * per signature / document timestamp the indication, detected PAdES level and which changes
 * EU DSS found in the incremental updates after it. Full reports are written to build/dss-diagnostics.
 */
class DssDiagnostics(
    private val environment: OfflineDssEnvironment,
    private val outputRoot: File = File("build/dss-diagnostics"),
) {
    fun validate(pdf: ByteArray, scenario: String): DssReport {
        val validator = PDFDocumentValidator(InMemoryDocument(pdf, "$scenario.pdf")).apply {
            setCertificateVerifier(environment.certificateVerifier())
        }
        val reports = validator.validateDocument()
        val report = DssReport(
            scenario = scenario,
            revisions = PdfRevisionLayout.describe(pdf),
            tokens = tokens(reports),
        )
        write(scenario, pdf, reports, report)
        return report
    }

    private fun tokens(reports: Reports): List<DssToken> {
        val diagnosticData = reports.diagnosticData
        val simpleReport = reports.simpleReport
        val signatures = diagnosticData.signatures.map { signature ->
            DssToken(
                id = signature.id,
                kind = DssToken.Kind.SIGNATURE,
                signer = signature.signingCertificate?.certificateDN,
                indication = simpleReport.getIndication(signature.id)?.name,
                subIndication = simpleReport.getSubIndication(signature.id)?.name,
                level = signature.signatureFormat?.name,
                errors = simpleReport.getAdESValidationErrors(signature.id).map { it.value },
                changesAfter = signature.pdfRevision?.let(::changes),
            )
        }
        val documentTimestamps = diagnosticData.timestampList
            .filter { it.pdfRevision != null }
            .map { timestamp ->
                DssToken(
                    id = timestamp.id,
                    kind = DssToken.Kind.DOCUMENT_TIMESTAMP,
                    signer = timestamp.signingCertificate?.certificateDN,
                    indication = simpleReport.getIndication(timestamp.id)?.name,
                    subIndication = simpleReport.getSubIndication(timestamp.id)?.name,
                    level = timestamp.type?.name,
                    errors = simpleReport.getAdESValidationErrors(timestamp.id).map { it.value },
                    changesAfter = changes(timestamp.pdfRevision),
                )
            }
        return signatures + documentTimestamps
    }

    private fun changes(revision: PDFRevisionWrapper) = RevisionChanges(
        fieldNames = revision.signatureFieldNames.orEmpty(),
        extensionChanges = revision.pdfExtensionChanges.describe(),
        signatureOrFormFillChanges = revision.pdfSignatureOrFormFillChanges.describe(),
        annotationChanges = revision.pdfAnnotationChanges.describe(),
        undefinedChanges = revision.pdfUndefinedChanges.describe(),
        visualDifferencePages = revision.pdfVisualDifferenceConcernedPages.orEmpty().map { it.toInt() },
        annotationOverlapPages = revision.pdfAnnotationsOverlapConcernedPages.orEmpty().map { it.toInt() },
        pageDifferencePages = revision.pdfPageDifferenceConcernedPages.orEmpty().map { it.toInt() },
    )

    private fun List<XmlObjectModification>?.describe(): List<String> =
        orEmpty().map { listOfNotNull(it.action?.name, it.type, it.fieldName, it.value).joinToString(" ") }

    private fun write(scenario: String, pdf: ByteArray, reports: Reports, report: DssReport) {
        val dir = outputRoot.resolve(scenario).apply { mkdirs() }
        dir.resolve("document.pdf").writeBytes(pdf)
        dir.resolve("simple-report.xml").writeText(reports.xmlSimpleReport)
        dir.resolve("detailed-report.xml").writeText(reports.xmlDetailedReport)
        dir.resolve("diagnostic-data.xml").writeText(reports.xmlDiagnosticData)
        dir.resolve("summary.txt").writeText(report.toString())
    }
}

data class DssReport(
    val scenario: String,
    val revisions: List<PdfRevisionLayout.Revision>,
    val tokens: List<DssToken>,
) {
    val signatures get() = tokens.filter { it.kind == DssToken.Kind.SIGNATURE }
    val documentTimestamps get() = tokens.filter { it.kind == DssToken.Kind.DOCUMENT_TIMESTAMP }

    override fun toString(): String = buildString {
        appendLine("=== EU DSS: $scenario ===")
        appendLine("Revisions (from incremental updates):")
        revisions.forEach { appendLine("  #${it.index} eof=${it.eofOffset}: ${it.contents.ifEmpty { listOf("(original document)") }}") }
        tokens.forEach { token ->
            appendLine("${token.kind} ${token.id}")
            appendLine("  signer:      ${token.signer}")
            appendLine("  indication:  ${token.indication} ${token.subIndication.orEmpty()}")
            appendLine("  level/type:  ${token.level}")
            if (token.errors.isNotEmpty()) appendLine("  errors:      ${token.errors}")
            token.changesAfter?.let { changes ->
                appendLine("  field(s):    ${changes.fieldNames}")
                appendLine("  changes in later revisions:")
                appendLine("    extension (DSS/timestamps): ${changes.extensionChanges}")
                appendLine("    signature/form fill:        ${changes.signatureOrFormFillChanges}")
                appendLine("    annotations:                ${changes.annotationChanges}")
                appendLine("    undefined (suspicious):     ${changes.undefinedChanges}")
                appendLine("    visual difference pages:    ${changes.visualDifferencePages}")
                appendLine("    annotation overlap pages:   ${changes.annotationOverlapPages}")
                appendLine("    page difference pages:      ${changes.pageDifferencePages}")
            }
        }
    }
}

data class DssToken(
    val id: String,
    val kind: Kind,
    val signer: String?,
    val indication: String?,
    val subIndication: String?,
    val level: String?,
    val errors: List<String>,
    val changesAfter: RevisionChanges?,
) {
    enum class Kind { SIGNATURE, DOCUMENT_TIMESTAMP }
}

data class RevisionChanges(
    val fieldNames: List<String>,
    val extensionChanges: List<String>,
    val signatureOrFormFillChanges: List<String>,
    val annotationChanges: List<String>,
    val undefinedChanges: List<String>,
    val visualDifferencePages: List<Int>,
    val annotationOverlapPages: List<Int>,
    val pageDifferencePages: List<Int>,
) {
    val hasVisualOrUndefinedChanges: Boolean
        get() = undefinedChanges.isNotEmpty() ||
            visualDifferencePages.isNotEmpty() ||
            annotationOverlapPages.isNotEmpty() ||
            pageDifferencePages.isNotEmpty()
}

/**
 * Rough per-revision overview of what each incremental update adds. Heuristic (scans the raw bytes
 * of each update), intended for understanding test documents, not for validation.
 */
object PdfRevisionLayout {
    data class Revision(val index: Int, val eofOffset: Long, val contents: List<String>)

    private val markers = linkedMapOf(
        "Signature" to Regex("""/Type\s*/Sig\b"""),
        "DocTimeStamp" to Regex("""/Type\s*/DocTimeStamp\b|/SubFilter\s*/ETSI\.RFC3161"""),
        "DSS" to Regex("""/DSS\b"""),
        "VRI" to Regex("""/VRI\b"""),
        "CRLs" to Regex("""/CRLs\b"""),
        "OCSPs" to Regex("""/OCSPs\b"""),
        "Page" to Regex("""/Type\s*/Page\b"""),
        "Widget" to Regex("""/Subtype\s*/Widget\b"""),
        "Annotation" to Regex("""/Subtype\s*/(Text|FreeText|Square|Circle|Stamp|Ink|Line|Polygon|Highlight)\b"""),
    )

    fun describe(pdf: ByteArray): List<Revision> {
        val eofs = PdfDocument(PdfReader(pdf.inputStream())).use { document ->
            PdfRevisionsReader(document.reader).allRevisions.map { it.eofOffset }
        }
        var start = 0L
        return eofs.mapIndexed { index, eof ->
            val end = eof.coerceAtMost(pdf.size.toLong())
            val segment = String(pdf, start.toInt(), (end - start).toInt(), Charsets.ISO_8859_1)
            start = end
            Revision(
                index = index,
                eofOffset = eof,
                contents = if (index == 0) emptyList() else markers.filterValues { it.containsMatchIn(segment) }.keys.toList(),
            )
        }
    }
}
