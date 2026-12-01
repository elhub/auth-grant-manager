package no.elhub.auth.common.documents.pdf.dss

import eu.europa.esig.dss.model.x509.CertificateToken
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier
import eu.europa.esig.dss.spi.x509.CommonTrustedCertificateSource
import java.security.cert.X509Certificate

/** Validation must stand on the evidence in the PDF, with only the roots supplied out of band. */
class OfflineDssEnvironment(private val roots: List<X509Certificate>) {
    fun certificateVerifier() = CommonCertificateVerifier().apply {
        addTrustedCertSources(
            CommonTrustedCertificateSource().apply {
                roots.forEach { addCertificate(CertificateToken(it)) }
            }
        )
        aiaSource = null
    }
}
