package no.elhub.auth.common.documents.pdf.dss

import no.elhub.auth.common.documents.pdf.CertificateProvider
import no.elhub.auth.common.documents.pdf.ITextPdfSignatureService
import no.elhub.auth.common.documents.pdf.SignatureProvider
import no.elhub.auth.v0.features.documents.TestPdfSigner
import no.elhub.auth.v0.features.documents.TsaConfig
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERUTF8String
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.CRLDistPoint
import org.bouncycastle.asn1.x509.DistributionPoint
import org.bouncycastle.asn1.x509.DistributionPointName
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.X509v2CRLBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.X509Certificate
import java.time.Instant
import java.util.Date

/** Private to the DSS scenarios; neither shared test certificates nor Vault are involved. */
internal class TestPki(val nationalId: String) : CertificateProvider, SignatureProvider {
    private data class Identity(val name: String, val keys: KeyPair, val cert: X509Certificate) {
        val dn = X500Name("CN=$name")
        val crlUrl = "http://crl.test/$name.crl"
        fun signer() = JcaContentSignerBuilder("SHA256withRSA").build(keys.private)
    }

    private var serial = 0L
    private val elhubRoot = issue("elhub-root")
    private val elhubCa = issue("elhub-ca", elhubRoot)
    private val elhub = issue("elhub", elhubCa, ca = false)
    private val bankRoot = issue("bankid-root")
    private val bankCa = issue("bankid-ca", bankRoot)
    private val endUser = issue("end-user", bankCa, ca = false) {
        addExtension(ASN1ObjectIdentifier(ITextPdfSignatureService.NATIONAL_ID_EXTENSION_OID), false, DERUTF8String(nationalId))
    }
    private val tsaRoot = issue("tsa-root")
    private val tsa = issue("tsa", tsaRoot, ca = false) {
        addExtension(Extension.extendedKeyUsage, true, ExtendedKeyUsage(KeyPurposeId.id_kp_timeStamping))
    }
    val tsaConfig = TsaConfig(tsa.keys.private, tsa.cert, listOf(tsa.cert, tsaRoot.cert))
    val roots = listOf(elhubRoot.cert, bankRoot.cert, tsaRoot.cert)

    private fun issue(
        name: String,
        issuer: Identity? = null,
        ca: Boolean = true,
        extra: JcaX509v3CertificateBuilder.() -> Unit = {},
    ): Identity {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val dn = X500Name("CN=$name")
        val now = Instant.now()
        val builder = JcaX509v3CertificateBuilder(
            issuer?.dn ?: dn,
            (++serial).toBigInteger(),
            Date.from(now.minusSeconds(3600)),
            Date.from(now.plusSeconds(86400)),
            dn,
            keys.public,
        ).apply {
            val extensions = JcaX509ExtensionUtils()
            addExtension(Extension.subjectKeyIdentifier, false, extensions.createSubjectKeyIdentifier(keys.public))
            issuer?.let { addExtension(Extension.authorityKeyIdentifier, false, extensions.createAuthorityKeyIdentifier(it.keys.public)) }
            addExtension(Extension.basicConstraints, true, BasicConstraints(ca))
            addExtension(Extension.keyUsage, true, KeyUsage(if (ca) KeyUsage.keyCertSign or KeyUsage.cRLSign else KeyUsage.digitalSignature))
            issuer?.let {
                val names = GeneralNames(GeneralName(GeneralName.uniformResourceIdentifier, it.crlUrl))
                val distributionPoint = DistributionPoint(DistributionPointName(names), null, null)
                addExtension(Extension.cRLDistributionPoints, false, CRLDistPoint(arrayOf(distributionPoint)))
            }
            extra()
        }
        val signer = issuer?.signer() ?: JcaContentSignerBuilder("SHA256withRSA").build(keys.private)
        return Identity(name, keys, JcaX509CertificateConverter().getCertificate(builder.build(signer)))
    }

    fun currentCrls(): Map<String, ByteArray> = listOf(elhubRoot, elhubCa, bankRoot, bankCa, tsaRoot).associate { ca ->
        val now = Instant.now()
        val crl = X509v2CRLBuilder(ca.dn, Date.from(now)).apply {
            setNextUpdate(Date.from(now.plusSeconds(3600)))
        }
        ca.crlUrl to crl.build(ca.signer()).encoded
    }

    fun bankIdSign(pdf: ByteArray) = TestPdfSigner.signWithChain(
        pdf,
        listOf(endUser.cert, bankCa.cert),
        endUser.keys.private,
        TestPdfSigner.SigningProfile.BASELINE_T,
        tsaConfig,
        certify = false,
    )

    override fun getElhubSigningCertificate() = elhub.cert
    override fun getElhubIntermediateCertificate() = elhubCa.cert
    override fun getBankIdRootCertificates() = listOf(bankRoot.cert)
    override fun getTsaRootCertificates() = listOf(tsaRoot.cert)
    override suspend fun fetchSignature(digest: ByteArray): ByteArray = Signature.getInstance("SHA256withRSA").run {
        initSign(elhub.keys.private)
        update(digest)
        sign()
    }
}
