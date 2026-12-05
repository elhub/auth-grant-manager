package no.elhub.auth.v0.features.documents

import com.itextpdf.signatures.ICrlClient
import io.ktor.server.application.Application
import io.ktor.server.plugins.di.dependencies
import no.elhub.auth.common.documents.pdf.CertificateProvider
import no.elhub.auth.common.documents.pdf.ElhubBaselineLt
import java.io.File
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

fun Application.stubElhubBaselineLt() {
    dependencies { provide<ElhubBaselineLt> { testElhubBaselineLt(resolve()) } }
}

fun testElhubBaselineLt(certificates: CertificateProvider): ElhubBaselineLt {
    val root = certificates.getElhubSigningCertificate()
    val pem = File(TestCertificateUtil.Constants.PRIVATE_KEY_LOCATION).readText()
    val privateKey = KeyFactory.getInstance("RSA").generatePrivate(
        PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem.substringAfter('\n').substringBefore("-----END")))
    )
    val rootKey = KeyPair(root.publicKey, privateKey)
    val factory = TestCertificateFactory()
    val tsaKey = factory.generateKeyPair()
    val tsa = factory.generateTsaCertificate(tsaKey, rootKey, root)
    val tsaConfig = TsaConfig(tsaKey.private, tsa, listOf(tsa, root))
    val crl = factory.generateCrl(root, privateKey).encoded
    return ElhubBaselineLt(
        { InMemoryTsaClient(tsaConfig) },
        listOf(root),
        null,
        ICrlClient { cert, _ -> if (cert == tsa || cert == certificates.getElhubIntermediateCertificate()) listOf(crl) else emptyList() },
    )
}
