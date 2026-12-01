package no.elhub.auth.common.documents.pdf.dss

import eu.europa.esig.dss.alert.LogOnStatusAlert
import eu.europa.esig.dss.alert.SilentOnStatusAlert
import eu.europa.esig.dss.model.InMemoryDocument
import eu.europa.esig.dss.model.x509.CertificateToken
import eu.europa.esig.dss.spi.validation.CommonCertificateVerifier
import eu.europa.esig.dss.spi.x509.CommonTrustedCertificateSource
import eu.europa.esig.dss.spi.x509.revocation.crl.ExternalResourcesCRLSource
import org.slf4j.event.Level
import java.security.cert.X509CRL
import java.security.cert.X509Certificate

/**
 * Offline EU DSS setup: only the given test roots are trusted, revocation data only comes from the
 * given CRLs, and no AIA/OCSP/online CRL lookups are made. Keeps the tests deterministic in CI.
 */
class OfflineDssEnvironment(
    private val trustedCertificates: List<X509Certificate>,
    private val crls: List<X509CRL> = emptyList(),
) {
    fun certificateVerifier(): CommonCertificateVerifier = CommonCertificateVerifier().apply {
        addTrustedCertSources(
            CommonTrustedCertificateSource().apply {
                trustedCertificates.forEach { addCertificate(CertificateToken(it)) }
            }
        )
        if (crls.isNotEmpty()) {
            crlSource = ExternalResourcesCRLSource(*crls.map { InMemoryDocument(it.encoded) }.toTypedArray())
        }
        ocspSource = null
        aiaSource = null

        // Test certificates are self-signed and have no CRL distribution points, so don't let
        // DSS abort extension/validation because of that. Log instead.
        alertOnMissingRevocationData = LogOnStatusAlert(Level.WARN)
        alertOnUncoveredPOE = LogOnStatusAlert(Level.WARN)
        alertOnNoRevocationAfterBestSignatureTime = LogOnStatusAlert(Level.WARN)
        alertOnInvalidTimestamp = LogOnStatusAlert(Level.WARN)
        augmentationAlertOnSelfSignedCertificateChains = SilentOnStatusAlert()
        augmentationAlertOnHigherSignatureLevel = SilentOnStatusAlert()
    }
}
