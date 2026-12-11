package no.elhub.auth.common.documents.pdf.dss

import eu.europa.esig.dss.enumerations.SignatureLevel
import eu.europa.esig.dss.model.InMemoryDocument
import eu.europa.esig.dss.pades.PAdESSignatureParameters
import eu.europa.esig.dss.pades.signature.PAdESService
import eu.europa.esig.dss.service.crl.OnlineCRLSource
import eu.europa.esig.dss.spi.client.http.MemoryDataLoader
import eu.europa.esig.dss.spi.x509.tsp.TSPSource

/**
 * Simulates what Idura says they do with Elhub-signed documents before the end user signs with BankID:
 * use EU DSS to augment the existing (PAdES-B-B) Elhub signature with the data needed for long-term
 * validation. EU DSS adds this as new incremental updates (document timestamp and/or /DSS dictionary).
 */
class IduraSimulator(
    private val environment: OfflineDssEnvironment,
    private val tspSource: TSPSource,
    private val currentCrls: () -> Map<String, ByteArray>,
) {
    fun extend(pdf: ByteArray, level: SignatureLevel = SignatureLevel.PAdES_BASELINE_LT): ByteArray {
        val verifier = environment.certificateVerifier().apply {
            crlSource = OnlineCRLSource(MemoryDataLoader(currentCrls()))
        }
        val service = PAdESService(verifier).apply { setTspSource(tspSource) }
        val parameters = PAdESSignatureParameters().apply { signatureLevel = level }
        val extended = service.extendDocument(InMemoryDocument(pdf), parameters)
        return extended.openStream().use { it.readAllBytes() }
    }
}
