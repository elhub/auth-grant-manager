package no.elhub.auth.common.documents.pdf

import com.itextpdf.kernel.crypto.DigestAlgorithms
import com.itextpdf.kernel.pdf.PdfDictionary
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfName
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.PdfRevisionsReader
import com.itextpdf.kernel.pdf.StampingProperties
import com.itextpdf.signatures.AccessPermissions
import com.itextpdf.signatures.BouncyCastleDigest
import com.itextpdf.signatures.IExternalSignatureContainer
import com.itextpdf.signatures.PdfPKCS7
import com.itextpdf.signatures.SignatureUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Security
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509CRL
import java.security.cert.X509Certificate
import java.util.Arrays
import java.util.Date
import com.itextpdf.signatures.PdfSigner as ITextPdfSigner

class ITextPdfSignatureService(
    private val certificateProvider: CertificateProvider,
    private val signatureProvider: SignatureProvider,
    private val baselineLt: ElhubBaselineLt? = null,
) : PdfSigner, PdfSignatureValidator {
    companion object {
        const val NATIONAL_ID_EXTENSION_OID = "2.16.578.1.61.2.4"
        const val EKU_TIME_STAMPING_OID = "1.3.6.1.5.5.7.3.8"
        const val SHA_256 = "SHA-256"

        const val SIGNATURE_ESTIMATED_SIZE = 8192
        private const val ELHUB_SIGNATURE_FIELD = "Signature1"

        init {
            if (Security.getProvider("BC") == null) {
                Security.addProvider(BouncyCastleProvider())
            }
        }
    }

    private val log = LoggerFactory.getLogger(ITextPdfSignatureService::class.java)

    override suspend fun sign(fileByteArray: ByteArray): ByteArray {
        val baselineLt = checkNotNull(baselineLt) { "Elhub B-LT configuration is required for signing" }
        val signingCert = certificateProvider.getElhubSigningCertificate()
        val certChain = arrayOf<Certificate>(signingCert, certificateProvider.getElhubIntermediateCertificate())
        val tsaClient = baselineLt.tsaClient()

        var capturedHash: ByteArray? = null
        var capturedAuthenticatedAttributes: ByteArray? = null
        var capturedPkcs7: PdfPKCS7? = null

        val captureContainer = object : IExternalSignatureContainer {
            override fun sign(data: InputStream): ByteArray {
                val sgn = PdfPKCS7(null as PrivateKey?, certChain, SHA_256, null, BouncyCastleDigest(), false)
                val hash = DigestAlgorithms.digest(data, MessageDigest.getInstance(SHA_256))
                val authenticatedAttributes = sgn.getAuthenticatedAttributeBytes(hash, ITextPdfSigner.CryptoStandard.CADES, emptyList(), null)
                capturedHash = hash
                capturedAuthenticatedAttributes = authenticatedAttributes
                capturedPkcs7 = sgn
                return ByteArray(0)
            }

            override fun modifySigningDictionary(signDic: PdfDictionary) {
                signDic.put(PdfName.Filter, PdfName.Adobe_PPKLite)
                signDic.put(PdfName.SubFilter, PdfName.ETSI_CAdES_DETACHED)
            }
        }

        val preparedOutput = ByteArrayOutputStream()
        val phase1Result = runCatching {
            val signer = ITextPdfSigner(
                PdfReader(fileByteArray.inputStream()),
                preparedOutput,
                StampingProperties().useAppendMode()
            )
            signer.signerProperties.setFieldName(ELHUB_SIGNATURE_FIELD)
            signer.signerProperties.setCertificationLevel(AccessPermissions.FORM_FIELDS_MODIFICATION)
            signer.signExternalContainer(captureContainer, SIGNATURE_ESTIMATED_SIZE + tsaClient.tokenSizeEstimate)
        }

        if (phase1Result.isFailure) throw PdfSigningException.SigningDataGenerationError

        val hash = capturedHash ?: throw PdfSigningException.SigningDataGenerationError
        val authenticatedAttributes = capturedAuthenticatedAttributes ?: throw PdfSigningException.SigningDataGenerationError
        val sgn = capturedPkcs7 ?: throw PdfSigningException.SigningDataGenerationError
        val preparedPdf = preparedOutput.toByteArray()

        val extSignature = signatureProvider.fetchSignature(authenticatedAttributes)

        return withContext(Dispatchers.IO) {
            try {
                sgn.setExternalSignatureValue(extSignature, null, "RSA", null)
                val encodedPkcs7 = sgn.getEncodedPKCS7(hash, ITextPdfSigner.CryptoStandard.CADES, tsaClient, emptyList(), null)
                val embedContainer = object : IExternalSignatureContainer {
                    override fun sign(data: InputStream): ByteArray = encodedPkcs7
                    override fun modifySigningDictionary(signDic: PdfDictionary) = Unit
                }

                val finalOutput = ByteArrayOutputStream()
                ITextPdfSigner.signDeferred(PdfReader(preparedPdf.inputStream()), ELHUB_SIGNATURE_FIELD, finalOutput, embedContainer)
                val signedPdf = finalOutput.toByteArray()
                baselineLt.appendValidationData(signedPdf, ELHUB_SIGNATURE_FIELD)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                log.warn("Failed to complete Elhub PDF seal", error)
                throw PdfSigningException.AddSignatureToSignatureError
            }
        }
    }

    override fun validateSignaturesAndReturnSignatory(
        file: ByteArray,
        originalFile: ByteArray
    ): PdfSignatory {
        val parsedDocument = parseDocument(file) ?: throw PdfValidationException.MissingElhubSignature

        val elhubExpectedCert = certificateProvider.getElhubSigningCertificate()

        val elhubSignature = parsedDocument.signatures.firstOrNull() ?: throw PdfValidationException.MissingElhubSignature

        if (!hasIssuerAndSerial(elhubSignature.signingCertificate, elhubExpectedCert)) {
            throw PdfValidationException.MissingElhubSignature
        }

        validateElhubSignature(elhubSignature, elhubExpectedCert)
        if (file.size < originalFile.size || !Arrays.equals(file, 0, originalFile.size, originalFile, 0, originalFile.size)) {
            throw PdfValidationException.OriginalDocumentMismatch
        }

        val expectedBankIdRoots = certificateProvider.getBankIdRootCertificates()
        val bankIdSignature = parsedDocument.signatures.getOrNull(1) ?: throw PdfValidationException.MissingBankIdSignature

        ensureNoDisallowedChangesBetweenSignatures(
            originalFile.size.toLong(),
            bankIdSignature,
            parsedDocument.allRevisionEofs
        )

        // The DSS shipped by Elhub is not evidence supplied for the BankID signature.
        val issuedCrls = if (originalFile.size > elhubSignature.revisionEof) {
            PdfDocument(PdfReader(originalFile.inputStream())).use {
                parseDssCrls(it.catalog.pdfObject.getAsDictionary(PdfName.DSS)).toSet()
            }
        } else {
            emptySet()
        }
        return validateBankIdSignatureAndReturnSignatory(
            signature = bankIdSignature,
            expectedRoots = expectedBankIdRoots,
            dssCrls = parsedDocument.dssCrls.filterNot { it in issuedCrls }
        )
    }

    private fun parseDocument(file: ByteArray): ParsedDocument? = runCatching {
        PdfDocument(PdfReader(file.inputStream())).use { document ->
            val signatureUtil = SignatureUtil(document)
            val parsedSignatures = signatureUtil.getSignatureNames().mapNotNull { fieldName ->
                parseSignature(signatureUtil, fieldName)
            }
            val dssDictionary = document.getCatalog().pdfObject.getAsDictionary(PdfName.DSS)
            ParsedDocument(
                signatures = parsedSignatures,
                allRevisionEofs = PdfRevisionsReader(document.reader)
                    .allRevisions
                    .map { it.eofOffset },
                dssCrls = parseDssCrls(dssDictionary)
            )
        }
    }.getOrNull()

    private fun parseDssCrls(dssDictionary: com.itextpdf.kernel.pdf.PdfDictionary?): List<X509CRL> {
        val crlArray = dssDictionary?.getAsArray(PdfName.CRLs) ?: return emptyList()
        val certFactory = CertificateFactory.getInstance("X.509")
        return crlArray
            .mapNotNull { it as? com.itextpdf.kernel.pdf.PdfStream }
            .mapNotNull { stream ->
                runCatching {
                    certFactory.generateCRL(ByteArrayInputStream(stream.bytes)) as X509CRL
                }.getOrNull()
            }
    }

    private fun parseSignature(signatureUtil: SignatureUtil, fieldName: String): ParsedSignature? {
        val signature = signatureUtil.getSignature(fieldName) ?: return null
        val pkcs7 = runCatching { signatureUtil.readSignatureData(fieldName) }.getOrNull() ?: return null
        val byteRange = signature.byteRange?.toLongArray() ?: longArrayOf()
        val revisionEof = signatureUtil.extractRevision(fieldName)?.use { it.readBytes().size.toLong() } ?: 0L
        return ParsedSignature(
            revisionEof = revisionEof,
            pkcs7 = pkcs7,
            signingCertificate = pkcs7.signingCertificate,
            certificateChain = pkcs7.signCertificateChain.filterIsInstance<X509Certificate>(),
            byteRange = byteRange
        )
    }

    private fun validateElhubSignature(
        signature: ParsedSignature,
        expectedElhubCert: X509Certificate,
    ) {
        if (!runCatching { signature.pkcs7.verifySignatureIntegrityAndAuthenticity() }.getOrDefault(false)) {
            throw PdfValidationException.InvalidElhubSignature
        }

        val signingCert = signature.signingCertificate
        if (signingCert == null || !areSameCertificate(signingCert, expectedElhubCert)) {
            throw PdfValidationException.ElhubSigningCertNotTrusted
        }
    }

    private fun ensureNoDisallowedChangesBetweenSignatures(
        originalSize: Long,
        bankIdSignature: ParsedSignature,
        allRevisionEofs: List<Long>,
    ) {
        // The stored PDF can end with an Elhub DSS update. Require the BankID revision to immediately follow it.
        // iText's revision EOF can include trailing EOL bytes beyond the signed byte range.
        val originalIdx = allRevisionEofs.indexOfFirst { it >= originalSize }
        val bankIdIdx = allRevisionEofs.indexOfFirst { it >= bankIdSignature.revisionEof }
        val range = bankIdSignature.byteRange
        if (originalIdx < 0 || bankIdIdx != originalIdx + 1 || range.size != 4 || range[0] != 0L || range[1] < originalSize) {
            throw PdfValidationException.ElhubSignatureModifiedAfterSigning
        }
    }

    private fun validateBankIdSignatureAndReturnSignatory(
        signature: ParsedSignature,
        expectedRoots: List<X509Certificate>,
        dssCrls: List<X509CRL>
    ): PdfSignatory {
        val signingCert = signature.signingCertificate ?: throw PdfValidationException.InvalidBankIdSignature

        if (!isIssuedByExpectedRoot(signingCert, signature.certificateChain, expectedRoots)) {
            throw PdfValidationException.BankIdSigningCertNotFromExpectedRoot
        }

        if (!runCatching { signature.pkcs7.verifySignatureIntegrityAndAuthenticity() }.getOrDefault(false)) {
            throw PdfValidationException.InvalidBankIdSignature
        }

        val trustedTimestampTime = findTrustedTimestampTime(signature.pkcs7, certificateProvider.getTsaRootCertificates())
            ?: throw PdfValidationException.MissingTrustedTimestamp

        if (trustedTimestampTime.before(signingCert.notBefore) || trustedTimestampTime.after(signingCert.notAfter)) {
            throw PdfValidationException.BankIdSigningCertNotValidAtTimestamp
        }

        ensureNoRevokedCertificateAt(
            timestampTime = trustedTimestampTime,
            certificateChain = signature.certificateChain,
            pkcs7 = signature.pkcs7,
            dssCrls = dssCrls
        )

        val nationalIdentityNumber = decodeNationalIdentityNumber(signingCert)
            ?: throw PdfValidationException.MissingNationalId

        return PdfSignatory(nationalIdentityNumber)
    }

    private fun findTrustedTimestampTime(
        signature: PdfPKCS7,
        tsaRoots: List<X509Certificate>
    ): Date? {
        if (signature.timeStampTokenInfo == null) return null
        if (!runCatching { signature.verifyTimestampImprint() }.getOrDefault(false)) return null

        val timestampSignature = signature.timestampSignatureContainer ?: return null
        if (!runCatching { timestampSignature.verifySignatureIntegrityAndAuthenticity() }.getOrDefault(false)) {
            return null
        }

        val timestampChain = timestampSignature.signCertificateChain.filterIsInstance<X509Certificate>()
        if (timestampChain.isEmpty()) return null
        val topOfTsaChain = timestampChain.lastOrNull() ?: return null
        val trustedRootMatch =
            timestampChain.any { cert -> tsaRoots.any { root -> areSameCertificate(cert, root) } } ||
                tsaRoots.any { root ->
                    runCatching {
                        topOfTsaChain.verify(root.publicKey)
                        true
                    }.getOrDefault(
                        false
                    )
                }
        if (!trustedRootMatch) return null
        val chainIntact = isCertificateChainIntact(timestampChain)
        if (!chainIntact) return null

        val tsaSigningCert = timestampChain.first()
        val ekus = tsaSigningCert.extendedKeyUsage.orEmpty()
        if (EKU_TIME_STAMPING_OID !in ekus) return null

        log.info("SubjectDN of timestamp signature: {}", topOfTsaChain.subjectDN)
        return runCatching { signature.timeStampDate.time }.getOrNull()
    }

    private fun ensureNoRevokedCertificateAt(
        timestampTime: Date,
        certificateChain: List<X509Certificate>,
        pkcs7: PdfPKCS7,
        dssCrls: List<X509CRL>
    ) {
        val revocations = buildList<X509CRL> {
            addAll(pkcs7.crLs.orEmpty().filterIsInstance<X509CRL>())
            addAll(pkcs7.signedDataCRLs.filterIsInstance<X509CRL>())
            addAll(dssCrls)
        }

        if (revocations.isEmpty()) throw PdfValidationException.BankIdSignatureNotPadesLT

        val revokedCertificate = certificateChain.firstOrNull { cert ->
            revocations.any { crl ->
                val revoked = crl.getRevokedCertificate(cert.serialNumber) ?: return@any false
                revoked.revocationDate == null || !revoked.revocationDate.after(timestampTime)
            }
        }

        if (revokedCertificate != null) throw PdfValidationException.BankIdCertificateRevoked
    }

    private fun decodeNationalIdentityNumber(certificate: X509Certificate): String? {
        val extensionValue = certificate.getExtensionValue(NATIONAL_ID_EXTENSION_OID) ?: return null
        val inner =
            runCatching { ASN1OctetString.getInstance(extensionValue).octets }.getOrNull() ?: return null
        val asn1 = runCatching { ASN1Primitive.fromByteArray(inner) }.getOrNull() ?: return null
        return (asn1 as? ASN1String)?.string
    }

    private fun hasIssuerAndSerial(cert: X509Certificate?, expected: X509Certificate): Boolean {
        if (cert == null) return false
        return cert.issuerX500Principal.name == expected.issuerX500Principal.name &&
            cert.serialNumber == expected.serialNumber
    }

    private fun isIssuedByExpectedRoot(
        signingCert: X509Certificate,
        chain: List<X509Certificate>,
        expectedRoots: List<X509Certificate>
    ): Boolean {
        val intermediateCert = chain.lastOrNull() ?: signingCert
        return expectedRoots.any { root ->
            runCatching {
                intermediateCert.verify(root.publicKey)
                true
            }.getOrDefault(false)
        }
    }

    private fun areSameCertificate(left: X509Certificate, right: X509Certificate): Boolean {
        val leftSpki = left.publicKey.encoded
        val rightSpki = right.publicKey.encoded
        return leftSpki.contentEquals(rightSpki) &&
            left.subjectX500Principal == right.subjectX500Principal
    }

    private fun isCertificateChainIntact(chain: List<X509Certificate>): Boolean {
        for (index in 0 until chain.lastIndex) {
            if (runCatching { chain[index].verify(chain[index + 1].publicKey) }.isFailure) {
                return false
            }
        }
        return true
    }

    private data class ParsedDocument(
        val signatures: List<ParsedSignature>,
        val allRevisionEofs: List<Long>,
        val dssCrls: List<X509CRL>,
    )

    private data class ParsedSignature(
        val revisionEof: Long,
        val pkcs7: PdfPKCS7,
        val signingCertificate: X509Certificate?,
        val certificateChain: List<X509Certificate>,
        val byteRange: LongArray,
    )
}
