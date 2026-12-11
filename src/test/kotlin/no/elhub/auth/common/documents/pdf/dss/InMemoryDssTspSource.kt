package no.elhub.auth.common.documents.pdf.dss

import eu.europa.esig.dss.enumerations.DigestAlgorithm
import eu.europa.esig.dss.model.TimestampBinary
import eu.europa.esig.dss.spi.x509.tsp.TSPSource
import no.elhub.auth.v0.features.documents.TsaConfig
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.cert.jcajce.JcaCertStore
import org.bouncycastle.cms.DefaultSignedAttributeTableGenerator
import org.bouncycastle.cms.jcajce.JcaSignerInfoGeneratorBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.operator.jcajce.JcaDigestCalculatorProviderBuilder
import org.bouncycastle.tsp.TimeStampRequestGenerator
import org.bouncycastle.tsp.TimeStampResponseGenerator
import org.bouncycastle.tsp.TimeStampTokenGenerator
import java.math.BigInteger
import java.security.SecureRandom
import java.util.Date

/**
 * EU DSS [TSPSource] that issues RFC 3161 timestamp tokens in memory, so EU DSS can create
 * document timestamps (PAdES-T / LTA) without contacting an online TSA.
 */
class InMemoryDssTspSource(
    @Transient private val config: TsaConfig,
) : TSPSource {

    override fun getTimeStampResponse(digestAlgorithm: DigestAlgorithm, digest: ByteArray): TimestampBinary {
        val algorithmOid = ASN1ObjectIdentifier(digestAlgorithm.oid)
        val request = TimeStampRequestGenerator().apply { setCertReq(true) }
            .generate(algorithmOid, digest, BigInteger(64, SecureRandom()))

        val digestProvider = JcaDigestCalculatorProviderBuilder().setProvider(PROVIDER).build()
        val contentSigner = JcaContentSignerBuilder("SHA256withRSA").setProvider(PROVIDER).build(config.privateKey)
        val signerInfo = JcaSignerInfoGeneratorBuilder(digestProvider)
            .setSignedAttributeGenerator(DefaultSignedAttributeTableGenerator())
            .build(contentSigner, config.certificate)
        val tokenGenerator = TimeStampTokenGenerator(
            signerInfo,
            digestProvider.get(AlgorithmIdentifier(algorithmOid)),
            ASN1ObjectIdentifier("1.2.3.4.5"),
        ).apply { addCertificates(JcaCertStore(config.chain)) }

        val response = TimeStampResponseGenerator(tokenGenerator, setOf(algorithmOid))
            .generateGrantedResponse(request, BigInteger(64, SecureRandom()), Date(), "Operation Okay")

        return TimestampBinary(requireNotNull(response.timeStampToken) { "In-memory TSA returned no token" }.encoded)
    }

    private companion object {
        const val PROVIDER = "BC"
    }
}
