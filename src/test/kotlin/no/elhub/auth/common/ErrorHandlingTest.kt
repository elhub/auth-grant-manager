package no.elhub.auth.common

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import no.elhub.auth.common.config.configureLogging
import no.elhub.auth.common.config.configureRequestTracing
import no.elhub.auth.common.config.jsonApiContentType
import no.elhub.auth.common.documents.pdf.PdfGenerationException
import no.elhub.auth.common.documents.pdf.PdfSigningException
import no.elhub.auth.common.documents.pdf.PdfValidationException
import no.elhub.auth.v0.features.businessprocesses.structuredata.common.ClientError
import no.elhub.auth.v1.api.common.errors.InputError
import no.elhub.auth.v1.domain.AuthorizationDocumentStatus
import no.elhub.auth.v1.features.documents.ConfirmDocumentError
import no.elhub.auth.v1.features.documents.InvalidDocumentScopes
import no.elhub.auth.v1.features.documents.creation.DocumentPreparationError
import no.elhub.auth.v1.features.grants.UpdateGrantError
import no.elhub.auth.v1.features.requests.creation.RedirectUriValidationError
import no.elhub.auth.v1.features.requests.creation.RequestPreparationError
import no.elhub.auth.v1.integrations.pdp.PdpAuthorizationException
import no.elhub.auth.v1.repositories.RepositoryReadError
import no.elhub.auth.v1.repositories.RepositoryWriteError
import no.elhub.devxp.jsonapi.response.JsonApiErrorCollection
import org.slf4j.LoggerFactory
import java.util.UUID

class ErrorHandlingTest : FunSpec({
    test("logs a document lookup rejection with its exception type and trace ID but no stack trace") {
        val traceId = UUID.randomUUID().toString()
        val path = "/access/v1/authorization-documents"
        val cause = DocumentPreparationError.RequestedPrincipalNameLookupFailure(ClientError.NotFound)
        val logger = LoggerFactory.getLogger("ErrorHandling") as Logger
        val appender = object : ListAppender<ILoggingEvent>() {
            override fun append(event: ILoggingEvent) {
                event.prepareForDeferredProcessing()
                super.append(event)
            }
        }
        appender.start()
        logger.addAppender(appender)
        try {
            testApplication {
                application {
                    configureRequestTracing()
                    configureLogging()
                    configureErrorHandling()
                    routing { post(path) { throw cause } }
                }

                val response = client.post(path) { header(V1_ELHUB_TRACE_ID_HEADER, traceId) }
                response.status shouldBe HttpStatusCode.UnprocessableEntity
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }

        val event = appender.list.single { it.mdcPropertyMap[TRACE_ID_MDC_KEY] == traceId }
        event.level shouldBe Level.INFO
        event.formattedMessage shouldBe
            "event=http_request_failed status=422 method=POST uri=$path exception=RequestedPrincipalNameLookupFailure"
        event.throwableProxy shouldBe null
    }

    test("logs an Ediel outage as a structured request failure") {
        val path = "/access/v1/ediel-outage"
        val cause = RedirectUriValidationError.EdielUnavailable()
        val logger = LoggerFactory.getLogger("ErrorHandling") as Logger
        val appender = ListAppender<ILoggingEvent>()
        appender.start()
        logger.addAppender(appender)
        try {
            testApplication {
                application {
                    configureErrorHandling()
                    routing { get(path) { throw cause } }
                }

                client.get(path).status shouldBe HttpStatusCode.InternalServerError
            }
        } finally {
            logger.detachAppender(appender)
            appender.stop()
        }

        val event = appender.list.single { it.formattedMessage.contains("uri=$path ") }
        event.level shouldBe Level.ERROR
        event.formattedMessage shouldBe "event=http_request_failed status=500 method=GET uri=$path exception=EdielUnavailable"
    }

    data class ErrorCase(
        val cause: Throwable,
        val status: HttpStatusCode,
        val title: String,
        val detail: String,
    )

    val elhubSignatureDetail = "The Elhub signature could not be validated. The AuthorizationDocument may have been tampered with."
    val endUserTitle = "End user signature validation failed"
    val invalidSignatureDetail = "The end user signature is invalid."
    val validationCases = listOf(
        PdfValidationException.ElhubSigningCertNotTrusted,
        PdfValidationException.InvalidElhubSignature,
        PdfValidationException.ElhubSignatureModifiedAfterSigning,
        PdfValidationException.MissingElhubSignature,
    ).map { ErrorCase(it, HttpStatusCode.UnprocessableEntity, "Elhub signature is not valid", elhubSignatureDetail) } +
        listOf(
            PdfValidationException.MissingTrustedTimestamp,
            PdfValidationException.BankIdSigningCertNotValidAtTimestamp,
            PdfValidationException.BankIdCertificateRevoked,
            PdfValidationException.BankIdSignatureNotPadesLT,
            PdfValidationException.InvalidBankIdSignature,
        ).map { ErrorCase(it, HttpStatusCode.UnprocessableEntity, endUserTitle, invalidSignatureDetail) } +
        listOf(
            ErrorCase(
                PdfValidationException.BankIdSigningCertNotFromExpectedRoot,
                HttpStatusCode.UnprocessableEntity,
                endUserTitle,
                "The end user signing certificate is not trusted.",
            ),
            ErrorCase(
                PdfValidationException.MissingBankIdSignature,
                HttpStatusCode.UnprocessableEntity,
                endUserTitle,
                "The AuthorizationDocument is missing the end user signature.",
            ),
            ErrorCase(
                PdfValidationException.MissingNationalId,
                HttpStatusCode.UnprocessableEntity,
                endUserTitle,
                "Could not extract the Norwegian national identity number from the end user signing certificate.",
            ),
            ErrorCase(
                PdfValidationException.OriginalDocumentMismatch,
                HttpStatusCode.UnprocessableEntity,
                "Original AuthorizationDocument mismatch",
                "The AuthorizationDocument provided for confirmation differs from the original generated AuthorizationDocument.",
            ),
        )

    val confirmationCases = listOf(
        ErrorCase(
            ConfirmDocumentError.InvalidGrantValidity(),
            HttpStatusCode.UnprocessableEntity,
            "Invalid grant validity",
            "The requested grant validity period has ended or ends before it starts.",
        ),
        ErrorCase(
            ConfirmDocumentError.NotAuthorized(),
            HttpStatusCode.Forbidden,
            "Agent not authorized",
            "The authorized agent is not permitted to confirm this document.",
        ),
        ErrorCase(
            ConfirmDocumentError.InvalidStatus(AuthorizationDocumentStatus.Approved),
            HttpStatusCode.Conflict,
            "Invalid document status",
            "AuthorizationDocument cannot be confirmed from status 'Approved'. Only Pending documents can be confirmed.",
        ),
        ErrorCase(
            ConfirmDocumentError.SignatoryResolutionFailed(),
            HttpStatusCode.UnprocessableEntity,
            "Signatory resolution failed",
            "The document signatory could not be resolved.",
        ),
        ErrorCase(
            ConfirmDocumentError.SignatoryNotAllowed(),
            HttpStatusCode.Forbidden,
            "Signatory not allowed",
            "The signer does not match the document's requestedOf agent.",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedMeteringPointsNotFound(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "One or more requested metering points could not be found",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedPrincipalHasMeteringPointWriteAccess(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal already owns at least one of the requested metering points",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedPrincipalCannotWriteAllMeteringPoints(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal does not own all requested metering points",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedPrincipalLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal could not be found",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedByLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested by could not be found",
        ),
        ErrorCase(
            DocumentPreparationError.RequestedPrincipalNameLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal could not be found",
        ),
        ErrorCase(
            RequestPreparationError.RequestedMeteringPointsNotFound(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "One or more requested metering points could not be found",
        ),
        ErrorCase(
            RequestPreparationError.RequestedPrincipalHasMeteringPointWriteAccess(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal already owns at least one of the requested metering points",
        ),
        ErrorCase(
            RequestPreparationError.RequestedPrincipalCannotWriteAllMeteringPoints(),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal does not own all requested metering points",
        ),
        ErrorCase(
            RequestPreparationError.RequestedPrincipalLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal could not be found",
        ),
        ErrorCase(
            RequestPreparationError.RequestedByLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested by could not be found",
        ),
        ErrorCase(
            RequestPreparationError.RequestedPrincipalNameLookupFailure(ClientError.NotFound),
            HttpStatusCode.UnprocessableEntity,
            "Validation error",
            "The requested principal could not be found",
        ),
        ErrorCase(
            RepositoryReadError.NotFoundError("sensitive read detail"),
            HttpStatusCode.NotFound,
            "Not found error",
            "The requested resource could not be found",
        ),
        ErrorCase(
            RepositoryWriteError.NotFoundError("sensitive write detail"),
            HttpStatusCode.NotFound,
            "Not found error",
            "The requested resource could not be found",
        ),
        ErrorCase(
            RepositoryWriteError.ConflictError("Already confirmed"),
            HttpStatusCode.Conflict,
            "Document conflict",
            "Already confirmed",
        ),
        ErrorCase(
            RepositoryWriteError.ExpiredError("Document expired"),
            HttpStatusCode.Gone,
            "Document expired",
            "Document expired",
        ),
    )

    val inputCases = listOf(
        ErrorCase(
            InputError.InvalidQueryParameterError("Invalid filter[status] value 'Unknown'. Valid values: Pending, Active, Expired"),
            HttpStatusCode.BadRequest,
            "Invalid input",
            "Invalid filter[status] value 'Unknown'. Valid values: Pending, Active, Expired",
        ),
    )

    val grantUpdateCases = listOf(
        ErrorCase(
            UpdateGrantError.NotAuthorized("Person cannot update authorization grant to status Exhausted."),
            HttpStatusCode.Forbidden,
            "Not allowed to update",
            "Person cannot update authorization grant to status Exhausted.",
        ),
        ErrorCase(
            UpdateGrantError.InvalidTransition(),
            HttpStatusCode.UnprocessableEntity,
            "Invalid status transition",
            "Only pending or active AuthorizationGrants may be revoked, and only active consumable grants may be exhausted.",
        ),
        ErrorCase(
            UpdateGrantError.Expired(),
            HttpStatusCode.UnprocessableEntity,
            "AuthorizationGrant has expired",
            "AuthorizationGrant has expired.",
        ),
    )

    (validationCases + confirmationCases + inputCases + grantUpdateCases).forEach { case ->
        test("maps ${case.cause::class.qualifiedName} to ${case.status.value} JSON:API error") {
            testApplication {
                application {
                    configureErrorHandling()
                    routing { get("/error") { throw case.cause } }
                }

                val response = client.get("/error")
                response.status shouldBe case.status
                response.contentType()?.withoutParameters() shouldBe jsonApiContentType
                val error = Json.decodeFromString<JsonApiErrorCollection>(response.bodyAsText()).errors.single()
                error.status shouldBe case.status.value.toString()
                error.title shouldBe case.title
                error.detail shouldBe case.detail
            }
        }
    }

    listOf(
        PdfGenerationException(IllegalStateException("secret generation error")),
        PdfSigningException.SigningDataGenerationError,
        PdfSigningException.AddSignatureToSignatureError,
        PdfSigningException.SignatureFetchingError,
        RepositoryReadError.UnexpectedError("secret database read error"),
        RepositoryWriteError.UnexpectedError("secret database write error"),
        InvalidDocumentScopes("secret stored document scope error"),
        PdpAuthorizationException("secret PDP authorization error"),
        RedirectUriValidationError.EdielUnavailable(),
        DocumentPreparationError.MeteringPointsServiceFailure(ClientError.NotFound),
        DocumentPreparationError.RequestedPrincipalLookupFailure(ClientError.ServerError),
        DocumentPreparationError.RequestedByLookupFailure(ClientError.ServerError),
        DocumentPreparationError.RequestedPrincipalNameLookupFailure(ClientError.ServerError),
        RequestPreparationError.MeteringPointsServiceFailure(ClientError.ServerError),
        RequestPreparationError.RequestedPrincipalLookupFailure(ClientError.ServerError),
        RequestPreparationError.RequestedByLookupFailure(ClientError.ServerError),
        RequestPreparationError.RequestedPrincipalNameLookupFailure(ClientError.ServerError),
    ).forEach { cause ->
        test("hides details of ${cause::class.qualifiedName} behind a generic 500 JSON:API error") {
            testApplication {
                application {
                    configureErrorHandling()
                    routing { get("/error") { throw cause } }
                }

                val response = client.get("/error")
                response.status shouldBe HttpStatusCode.InternalServerError
                response.contentType()?.withoutParameters() shouldBe jsonApiContentType
                val error = Json.decodeFromString<JsonApiErrorCollection>(response.bodyAsText()).errors.single()
                error.status shouldBe "500"
                error.title shouldBe "Internal server error"
                error.detail shouldBe "An internal server error occurred"
            }
        }
    }
})
