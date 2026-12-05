package no.elhub.auth.common.documents.pdf

import com.itextpdf.io.resolver.resource.IAdvancedResourceRetriever
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.PdfWriter
import com.itextpdf.kernel.pdf.StampingProperties
import com.itextpdf.signatures.CrlClientOnline
import com.itextpdf.signatures.ICrlClient
import com.itextpdf.signatures.IOcspClient
import com.itextpdf.signatures.ITSAClient
import com.itextpdf.signatures.IssuingCertificateRetriever
import com.itextpdf.signatures.LtvVerification
import com.itextpdf.signatures.OcspClientBouncyCastle
import com.itextpdf.signatures.TSAClientBouncyCastle
import com.itextpdf.signatures.validation.SignatureValidationProperties
import com.itextpdf.signatures.validation.ValidatorChainBuilder
import com.itextpdf.signatures.validation.context.CertificateSources
import com.itextpdf.signatures.validation.context.TimeBasedContext
import com.itextpdf.signatures.validation.context.TimeBasedContexts
import com.itextpdf.signatures.validation.context.ValidatorContexts
import com.itextpdf.signatures.validation.report.ValidationReport
import com.itextpdf.signatures.validation.report.pades.PAdESLevel
import com.itextpdf.signatures.validation.report.pades.PAdESLevelReportGenerator
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.Base64

class ElhubBaselineLt(
    val tsaClient: () -> ITSAClient,
    private val trustAnchors: List<Certificate>,
    private val ocspClient: IOcspClient?,
    private val crlClient: ICrlClient,
    private val resources: IAdvancedResourceRetriever = PkiResources(emptySet()),
) {
    fun appendValidationData(pdf: ByteArray, fieldName: String): ByteArray {
        val output = ByteArrayOutputStream()
        PdfDocument(PdfReader(pdf.inputStream()), PdfWriter(output), StampingProperties().useAppendMode()).use { document ->
            val retriever = IssuingCertificateRetriever().withResourceRetriever(resources)
            retriever.setTrustedCertificates(trustAnchors)
            val ltv = LtvVerification(document).setIssuingCertificateRetriever(retriever)
            check(
                ltv.addVerification(
                    fieldName,
                    ocspClient,
                    crlClient,
                    LtvVerification.CertificateOption.ALL_CERTIFICATES,
                    LtvVerification.Level.OCSP_CRL,
                    LtvVerification.CertificateInclusion.YES,
                )
            ) { "No revocation evidence for the Elhub seal" }
            ltv.merge()
        }

        val result = output.toByteArray()
        PdfDocument(PdfReader(result.inputStream())).use { document ->
            val levels = PAdESLevelReportGenerator()
            // The signature and chain validators must share the certificates discovered in the PDF.
            val retriever = IssuingCertificateRetriever().withResourceRetriever(PkiResources(emptySet()))
            retriever.setTrustedCertificates(trustAnchors)
            val validation = ValidatorChainBuilder()
                .withIssuingCertificateRetrieverFactory { retriever }
                .withAdvancedResourceRetriever { PkiResources(emptySet()) }
                .withSignatureValidationProperties(
                    SignatureValidationProperties().setRevocationOnlineFetching(
                        ValidatorContexts.all(),
                        CertificateSources.all(),
                        TimeBasedContexts.all(),
                        SignatureValidationProperties.OnlineFetching.NEVER_FETCH,
                    ).setFreshness(
                        ValidatorContexts.all(),
                        CertificateSources.all(),
                        TimeBasedContexts.of(TimeBasedContext.HISTORICAL),
                        SignatureValidationProperties.DEFAULT_FRESHNESS_PRESENT_CRL,
                    )
                )
                .withPAdESLevelReportGenerator(levels)
                .buildSignatureValidator(document)
                .validateSignatures()
            val level = levels.report.getSignatureReport(fieldName)
            check(validation.validationResult == ValidationReport.ValidationResult.VALID && level?.level == PAdESLevel.B_LT) {
                "Elhub seal did not pass offline B-LT validation: ${validation.validationResult}, profile ${level?.level}; " +
                    validation.failures.joinToString { it.message }
            }
        }
        return result
    }

    companion object {
        fun online(tsaUrl: String, trustPath: String, evidenceHosts: Set<String>, authorization: () -> String): ElhubBaselineLt {
            val url = URI(tsaUrl).toURL()
            require(url.protocol == "https" && url.host.isNotBlank() && url.userInfo == null) { "Expected an HTTPS TSA URL" }
            val tsa = PkiResources(setOf(url.host.lowercase()))
            val resources = PkiResources(evidenceHosts)
            val trust = File(trustPath).inputStream().use {
                CertificateFactory.getInstance("X.509").generateCertificates(it).toList()
            }
            require(trust.isNotEmpty()) { "No trust anchors configured for Elhub B-LT" }
            return ElhubBaselineLt(
                tsaClient = {
                    object : TSAClientBouncyCastle(tsaUrl) {
                        override fun getTSAResponse(requestBytes: ByteArray): ByteArray = checkNotNull(
                            tsa.getByteArray(
                                url,
                                requestBytes,
                                mapOf("Content-Type" to "application/timestamp-query", "Authorization" to authorization()),
                            )
                        )
                    }
                },
                trustAnchors = trust,
                ocspClient = OcspClientBouncyCastle().withResourceRetriever(resources),
                crlClient = CrlClientOnline().withResourceRetriever(resources),
                resources = resources,
            )
        }
    }
}

internal class BankIdTsaAuthorization(tokenUrl: String, clientId: String, clientSecret: String) {
    private val url = URI(tokenUrl).toURL().also {
        require(it.protocol == "https" && it.host.isNotBlank() && it.userInfo == null) { "Expected an HTTPS TSA token URL" }
    }
    private val resources = PkiResources(setOf(url.host.lowercase()))
    private val json = Json { ignoreUnknownKeys = true }
    private val basicAuth = "Basic " + Base64.getEncoder().encodeToString("$clientId:$clientSecret".toByteArray())
    private var cached: Pair<String, Instant>? = null

    @Synchronized
    fun authorization(): String {
        val now = Instant.now()
        cached?.let { (token, expiry) -> if (now.isBefore(expiry)) return token }
        val response = checkNotNull(
            resources.getByteArray(
                url,
                "grant_type=client_credentials&scope=esign%2Fqtsa".toByteArray(),
                mapOf("Content-Type" to "application/x-www-form-urlencoded", "Authorization" to basicAuth),
            )
        )
        val token = try {
            json.decodeFromString<Token>(response.decodeToString())
        } catch (_: SerializationException) {
            error("Invalid TSA access token response")
        }
        check(token.accessToken.isNotBlank() && token.expiresIn > 0) { "Invalid TSA access token response" }
        return "Bearer ${token.accessToken}".also { cached = it to now.plusSeconds(token.expiresIn - 20) }
    }

    @Serializable
    private data class Token(
        @SerialName("access_token") val accessToken: String,
        @SerialName("expires_in") val expiresIn: Long,
    )
}

private class PkiResources(private val allowedHosts: Set<String>) : IAdvancedResourceRetriever {
    override fun getInputStreamByUrl(url: URL) = getByteArrayByUrl(url)?.inputStream()
    override fun getByteArrayByUrl(url: URL) = getByteArray(url, null, emptyMap())
    override fun get(url: URL, request: ByteArray, headers: Map<String, String>) = getByteArray(url, request, headers)?.inputStream()

    fun getByteArray(url: URL, request: ByteArray?, headers: Map<String, String>): ByteArray? {
        if (url.protocol !in setOf("http", "https") || url.host.lowercase() !in allowedHosts || url.userInfo != null) return null
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            headers.forEach(connection::setRequestProperty)
            if (request != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.outputStream.use { it.write(request) }
            }
            check(connection.responseCode in 200..299) { "PKI endpoint returned HTTP ${connection.responseCode}" }
            val limit = 10 * 1024 * 1024
            return connection.inputStream.use { it.readNBytes(limit + 1) }.also {
                check(it.size <= limit) { "PKI response exceeds size limit" }
            }
        } finally {
            connection.disconnect()
        }
    }
}
