package no.elhub.auth.common

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import no.elhub.auth.common.auth.PartyType
import no.elhub.auth.common.config.NoAcceptableJsonResponse
import no.elhub.auth.common.config.acceptedJsonType
import no.elhub.auth.common.config.isV1Request
import no.elhub.auth.common.config.jsonApiContentType
import no.elhub.auth.common.documents.pdf.PdfGenerationException
import no.elhub.auth.common.documents.pdf.PdfSigningException
import no.elhub.auth.common.documents.pdf.PdfValidationException
import no.elhub.auth.common.integrations.DependencyUnavailableException
import no.elhub.auth.v0.features.businessprocesses.structuredata.common.ClientError
import no.elhub.auth.v0.features.common.buildApiErrorResponse
import no.elhub.auth.v0.features.common.toInternalServerApiErrorResponse
import no.elhub.auth.v0.features.common.toNotAcceptedErrorResponse
import no.elhub.auth.v0.features.common.toNotFoundApiErrorResponse
import no.elhub.auth.v0.features.common.toValidationApiErrorResponse
import no.elhub.auth.v1.Errors
import no.elhub.auth.v1.api.common.errors.InputError
import no.elhub.auth.v1.domain.DomainError
import no.elhub.auth.v1.features.documents.ConfirmDocumentError
import no.elhub.auth.v1.features.documents.GetDocumentError
import no.elhub.auth.v1.features.documents.InvalidDocumentScopes
import no.elhub.auth.v1.features.documents.creation.DocumentCreationAgentError
import no.elhub.auth.v1.features.documents.creation.DocumentPreparationError
import no.elhub.auth.v1.features.grants.GetGrantError
import no.elhub.auth.v1.features.grants.UpdateGrantError
import no.elhub.auth.v1.features.requests.GetRequestError
import no.elhub.auth.v1.features.requests.UpdateRequestError
import no.elhub.auth.v1.features.requests.creation.RedirectUriValidationError
import no.elhub.auth.v1.features.requests.creation.RequestCreationAgentError
import no.elhub.auth.v1.features.requests.creation.RequestPreparationError
import no.elhub.auth.v1.integrations.pdp.PdpAuthorizationException
import no.elhub.auth.v1.repositories.RepositoryReadError
import no.elhub.auth.v1.repositories.RepositoryWriteError
import no.elhub.devxp.jsonapi.response.JsonApiErrorCollection
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("ErrorHandling")

class InvalidTraceIdException : Exception()

@OptIn(ExperimentalSerializationApi::class)
fun Application.configureErrorHandling() {
    install(StatusPages) {
        exception<NoAcceptableJsonResponse> { call, _ ->
            val (status, body) = toNotAcceptedErrorResponse()
            call.respondError(status, body)
        }
        exception<InvalidTraceIdException> { call, _ ->
            val (status, body) =
                buildApiErrorResponse(
                    status = HttpStatusCode.BadRequest,
                    title = "Invalid trace ID",
                    detail = "Elhub-Trace-Id header must be a valid UUID",
                )
            call.respond(status, body)
        }
        exception<Errors> { call, cause ->
            val (status, body) = cause.toApiErrorResponse()
            call.respondError(status, body)
        }
        exception<PdfValidationException> { call, cause ->
            val (status, body) = cause.toApiErrorResponse()
            call.respondError(status, body)
        }
        exception<PdfSigningException> { call, cause ->
            logger.error("Failed to sign PDF", cause)
            val (status, body) = toInternalServerApiErrorResponse()
            call.respondError(status, body)
        }
        exception<PdfGenerationException> { call, cause ->
            logger.error("Failed to generate PDF", cause)
            val (status, body) = toInternalServerApiErrorResponse()
            call.respondError(status, body)
        }
        exception<InvalidDocumentScopes> { call, cause ->
            logger.error("Invalid authorization document scopes", cause)
            val (status, body) = toInternalServerApiErrorResponse()
            call.respondError(status, body)
        }
        exception<PdpAuthorizationException> { call, cause ->
            logger.error("PDP authorization check failed", cause)
            val (status, body) = toInternalServerApiErrorResponse()
            call.respondError(status, body)
        }
        exception<DependencyUnavailableException> { call, cause ->
            logger.error("Dependent service is temporarily unavailable", cause)
            val (status, body) = toDependencyUnavailableApiErrorResponse()
            call.respondError(status, body)
        }
        exception<Throwable> { call, cause ->
            logger.error("Unhandled exception", cause)
            val (status, body) = toInternalServerApiErrorResponse()
            call.respondError(status, body)
        }
    }
}

internal suspend fun ApplicationCall.respondError(status: HttpStatusCode, body: JsonApiErrorCollection) {
    val contentType = if (isV1Request) {
        response.headers.append(HttpHeaders.Vary, HttpHeaders.Accept)
        acceptedJsonType() ?: jsonApiContentType
    } else {
        jsonApiContentType
    }
    // Keep the original error even when the client accepts only PDF and there is no PDF error format.
    respondText(Json.encodeToString(body), contentType, status)
}

private fun toDependencyUnavailableApiErrorResponse() = buildApiErrorResponse(
    status = HttpStatusCode.ServiceUnavailable,
    title = "Service temporarily unavailable",
    detail = "The request could not be completed because a dependent service is temporarily unavailable. Please try again later.",
)

private fun PdfValidationException.toApiErrorResponse() =
    when (this) {
        PdfValidationException.ElhubSigningCertNotTrusted,
        PdfValidationException.InvalidElhubSignature,
        PdfValidationException.ElhubSignatureModifiedAfterSigning,
        PdfValidationException.MissingElhubSignature,
        -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Elhub signature is not valid",
                detail = "The Elhub signature could not be validated. The AuthorizationDocument may have been tampered with.",
            )
        }

        PdfValidationException.BankIdSigningCertNotFromExpectedRoot -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "End user signature validation failed",
                detail = "The end user signing certificate is not trusted.",
            )
        }

        PdfValidationException.MissingTrustedTimestamp,
        PdfValidationException.BankIdSigningCertNotValidAtTimestamp,
        PdfValidationException.BankIdCertificateRevoked,
        PdfValidationException.BankIdSignatureNotPadesLT,
        PdfValidationException.InvalidBankIdSignature,
        -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "End user signature validation failed",
                detail = "The end user signature is invalid.",
            )
        }

        PdfValidationException.MissingBankIdSignature -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "End user signature validation failed",
                detail = "The AuthorizationDocument is missing the end user signature.",
            )
        }

        PdfValidationException.MissingNationalId -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "End user signature validation failed",
                detail = "Could not extract the Norwegian national identity number from the end user signing certificate.",
            )
        }

        PdfValidationException.OriginalDocumentMismatch -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Original AuthorizationDocument mismatch",
                detail = "The AuthorizationDocument provided for confirmation differs from the original generated AuthorizationDocument.",
            )
        }
    }

private fun toMetadataApiErrorResponse(role: String, title: String, typeDescription: String, expectedAgentType: PartyType) =
    buildApiErrorResponse(
        status = HttpStatusCode.UnprocessableEntity,
        title = title,
        detail = "data.meta.$role must identify ${expectedAgentType.toApiDescription()} for $typeDescription.",
    )

private fun PartyType.toApiDescription() = when (this) {
    PartyType.Organization -> "an organization"
    PartyType.OrganizationEntity -> "a market entity"
    PartyType.Person -> "a person"
    PartyType.System -> "a system"
}

private fun DocumentCreationAgentError.toApiErrorResponse() =
    when (this) {
        is DocumentCreationAgentError.RequestedByNotAllowed ->
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Caller not allowed",
                detail = "Only authenticated market entities can create documents of type '$documentType'.",
            )

        is DocumentCreationAgentError.RequestedOfNotAllowed ->
            toMetadataApiErrorResponse("requestedOf", "Invalid requestedOf", "document type '$documentType'", expectedAgentType)

        is DocumentCreationAgentError.RequestedPrincipalNotAllowed ->
            toMetadataApiErrorResponse("requestedPrincipal", "Invalid requestedPrincipal", "document type '$documentType'", expectedAgentType)
    }

private fun RequestCreationAgentError.toApiErrorResponse() =
    when (this) {
        is RequestCreationAgentError.RequestedByNotAllowed ->
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Caller not allowed",
                detail = "Only authenticated market entities can create requests of type '$requestType'.",
            )

        is RequestCreationAgentError.RequestedOfNotAllowed ->
            toMetadataApiErrorResponse("requestedOf", "Invalid requestedOf", "request type '$requestType'", expectedAgentType)

        is RequestCreationAgentError.RequestedPrincipalNotAllowed ->
            toMetadataApiErrorResponse("requestedPrincipal", "Invalid requestedPrincipal", "request type '$requestType'", expectedAgentType)
    }

// TODO revise messages and map all errors
private fun Errors.toApiErrorResponse() =
    when (this) {
        is DocumentCreationAgentError -> toApiErrorResponse()

        is RequestCreationAgentError -> toApiErrorResponse()

        is RedirectUriValidationError.NotRegisteredInEdiel -> toValidationApiErrorResponse(detail)

        is RedirectUriValidationError.DoesNotMatchEdiel -> toValidationApiErrorResponse(detail)

        is RedirectUriValidationError.EdielUnavailable -> {
            logger.error("Failed to validate redirect URI against Ediel", failure)
            toInternalServerApiErrorResponse()
        }

        is RepositoryReadError.NotFoundError -> {
            toNotFoundApiErrorResponse()
        }

        is RepositoryReadError.UnexpectedError -> {
            toInternalServerApiErrorResponse()
        }

        is RepositoryWriteError.NotFoundError -> toNotFoundApiErrorResponse()

        is RepositoryWriteError.ConflictError -> buildApiErrorResponse(
            status = HttpStatusCode.Conflict,
            title = "Document conflict",
            detail = detail,
        )

        is RepositoryWriteError.ExpiredError -> buildApiErrorResponse(
            status = HttpStatusCode.Gone,
            title = "Document expired",
            detail = detail,
        )

        is RepositoryWriteError.UnexpectedError -> toInternalServerApiErrorResponse()

        is ConfirmDocumentError.NotAuthorized -> buildApiErrorResponse(
            status = HttpStatusCode.Forbidden,
            title = "Agent not authorized",
            detail = detail,
        )

        is ConfirmDocumentError.InvalidStatus -> buildApiErrorResponse(
            status = HttpStatusCode.Conflict,
            title = "Invalid document status",
            detail = detail,
        )

        is ConfirmDocumentError.SignatoryResolutionFailed -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Signatory resolution failed",
            detail = detail,
        )

        is ConfirmDocumentError.SignatoryNotAllowed -> buildApiErrorResponse(
            status = HttpStatusCode.Forbidden,
            title = "Signatory not allowed",
            detail = detail,
        )

        is GetDocumentError.NotAuthorized -> {
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Agent not authorized",
                detail = "The agent is not allowed to access this resource",
            )
        }

        is GetRequestError.NotAuthorized -> {
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Agent not authorized",
                detail = "The agent is not allowed to access this resource",
            )
        }

        is GetGrantError.NotAuthorized -> {
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Agent not authorized",
                detail = "The agent is not allowed to access this resource",
            )
        }

        is UpdateGrantError.NotAuthorized -> buildApiErrorResponse(
            status = HttpStatusCode.Forbidden,
            title = "Not allowed to update",
            detail = detail,
        )

        is UpdateGrantError.InvalidTransition -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid status transition",
            detail = detail,
        )

        is UpdateGrantError.TypeMismatch -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid field value",
            detail = detail,
        )

        is UpdateGrantError.Expired -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "AuthorizationGrant has expired",
            detail = detail,
        )

        is UpdateRequestError.NotAuthorized -> buildApiErrorResponse(
            status = HttpStatusCode.Forbidden,
            title = "Not allowed to update",
            detail = detail,
        )

        is UpdateRequestError.InvalidTransition -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid status transition",
            detail = detail,
        )

        is UpdateRequestError.AlreadyProcessed -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid status state",
            detail = detail,
        )

        is UpdateRequestError.Expired -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "AuthorizationRequest has expired",
            detail = detail,
        )

        is ConfirmDocumentError.InvalidGrantValidity -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid grant validity",
            detail = detail,
        )

        is UpdateRequestError.InvalidGrantValidity -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Invalid grant validity",
            detail = detail,
        )

        is UpdateRequestError.UnsupportedRequestedOf -> buildApiErrorResponse(
            status = HttpStatusCode.UnprocessableEntity,
            title = "Unsupported requestedOf agent",
            detail = detail,
        )

        is DomainError.InvalidExternalAgentIdentifier -> {
            buildApiErrorResponse(
                status = HttpStatusCode.BadRequest,
                title = "Invalid external agent identifier",
                detail = detail,
            )
        }

        is InputError.MissingInputError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Missing input",
                detail = detail,
            )
        }

        is InputError.InvalidQueryParameterError -> buildApiErrorResponse(
            status = HttpStatusCode.BadRequest,
            title = "Invalid input",
            detail = detail,
        )

        is InputError.MalformedInputError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Malformed input",
                detail = detail,
            )
        }

        is InputError.MissingIdError -> buildApiErrorResponse(
            status = HttpStatusCode.BadRequest,
            title = "Missing input",
            detail = detail,
        )

        is InputError.MalformedIdError -> buildApiErrorResponse(
            status = HttpStatusCode.BadRequest,
            title = "Malformed input",
            detail = detail,
        )

        is InputError.DataIdMismatchError -> buildApiErrorResponse(
            status = HttpStatusCode.Conflict,
            title = "ID mismatch",
            detail = detail,
        )

        is InputError.IdMismatchError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid authorization document request",
                detail = detail,
            )
        }

        is InputError.MissingFieldError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Missing required field",
                detail = detail,
            )
        }

        is InputError.InvalidFieldValueError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid field value",
                detail = detail,
            )
        }

        is DomainError.InvalidScopeConstraint -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid field value",
                detail = detail,
            )
        }

        is DomainError.UnsupportedScopeConstraintAttribute -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid field value",
                detail = detail,
            )
        }

        is InputError.ContentTooLargeError -> {
            buildApiErrorResponse(
                status = HttpStatusCode.PayloadTooLarge,
                title = "Content too large",
                detail = detail,
            )
        }

        is DomainError.InvalidMeteringPointId -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid metering point id",
                detail = detail,
            )
        }

        is InputError.InvalidCreateAuthorizationDocumentPayload -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid authorization document request",
                detail = detail,
            )
        }

        is InputError.InvalidCreateAuthorizationRequestPayload -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid authorization request",
                detail = detail,
            )
        }

        is InputError.RequestedOfRequestedPrincipalMismatch -> {
            buildApiErrorResponse(
                status = HttpStatusCode.UnprocessableEntity,
                title = "Invalid authorization recipient",
                detail = "RequestedOf is not allowed to represent RequestedPrincipal",
            )
        }

        is InputError.RequestedScopeNotAllowed -> {
            buildApiErrorResponse(
                status = HttpStatusCode.Forbidden,
                title = "Requested scope is not authorized",
                detail = "RequestedBy is not allowed to request the specified scope from RequestedPrincipal",
            )
        }

        is DocumentPreparationError.RequestedMeteringPointsNotFound -> {
            toValidationApiErrorResponse(detail)
        }

        is DocumentPreparationError.RequestedPrincipalHasMeteringPointWriteAccess,
        is DocumentPreparationError.RequestedPrincipalCannotWriteAllMeteringPoints -> {
            toValidationApiErrorResponse(detail)
        }

        is DocumentPreparationError.MeteringPointsServiceFailure -> {
            logger.error("Failed to fetch requested metering points: {}", clientError)
            when (clientError) {
                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()
                else -> toInternalServerApiErrorResponse()
            }
        }

        is DocumentPreparationError.RequestedPrincipalLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested principal could not be found")
                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve Elhub internal organisation ID: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        is DocumentPreparationError.RequestedByLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested by could not be found")
                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve requested by data: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        is DocumentPreparationError.RequestedPrincipalNameLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested principal could not be found")
                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve requested principal data: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        is RequestPreparationError.RequestedMeteringPointsNotFound -> {
            toValidationApiErrorResponse(detail)
        }

        is RequestPreparationError.RequestedPrincipalHasMeteringPointWriteAccess,
        is RequestPreparationError.RequestedPrincipalCannotWriteAllMeteringPoints -> {
            toValidationApiErrorResponse(detail)
        }

        is RequestPreparationError.MeteringPointsServiceFailure -> {
            logger.error("Failed to fetch requested metering points: {}", clientError)
            if (clientError == ClientError.ServiceUnavailable) {
                toDependencyUnavailableApiErrorResponse()
            } else {
                toInternalServerApiErrorResponse()
            }
        }

        is RequestPreparationError.RequestedPrincipalLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested principal could not be found")

                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve Elhub internal organisation ID: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        is RequestPreparationError.RequestedByLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested by could not be found")

                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve requested by data: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        is RequestPreparationError.RequestedPrincipalNameLookupFailure -> {
            when (clientError) {
                ClientError.NotFound -> toValidationApiErrorResponse("The requested principal could not be found")

                ClientError.ServiceUnavailable -> toDependencyUnavailableApiErrorResponse()

                else -> {
                    logger.error("Failed to resolve requested principal data: {}", clientError)
                    toInternalServerApiErrorResponse()
                }
            }
        }

        else -> {
            throw Exception("Unimplemented")
        }
    }
