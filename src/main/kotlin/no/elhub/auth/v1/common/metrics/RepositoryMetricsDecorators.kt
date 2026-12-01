package no.elhub.auth.v1.common.metrics

import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.domain.AuthorizationDocument
import no.elhub.auth.v1.domain.AuthorizationGrant
import no.elhub.auth.v1.domain.AuthorizationRequest
import no.elhub.auth.v1.domain.TextLanguage
import no.elhub.auth.v1.repositories.DocumentRepository
import no.elhub.auth.v1.repositories.RequestRepository
import kotlin.uuid.Uuid

class RequestRepositoryMetricsDecorator(
    private val delegate: RequestRepository,
    private val metrics: V1AuthorizationEventMetrics,
) : RequestRepository by delegate {
    override suspend fun insert(request: AuthorizationRequest): AuthorizationRequest =
        delegate.insert(request).also(metrics::requestCreated)

    override suspend fun accept(requestId: Uuid, grants: List<AuthorizationGrant>, textLanguage: TextLanguage): AuthorizationRequest =
        delegate.accept(requestId, grants, textLanguage).also(metrics::requestApproved)

    override suspend fun reject(requestId: Uuid, textLanguage: TextLanguage): AuthorizationRequest =
        delegate.reject(requestId, textLanguage).also(metrics::requestRejected)
}

class DocumentRepositoryMetricsDecorator(
    private val delegate: DocumentRepository,
    private val metrics: V1AuthorizationEventMetrics,
) : DocumentRepository by delegate {
    override suspend fun insert(document: AuthorizationDocument): AuthorizationDocument =
        delegate.insert(document).also(metrics::documentCreated)

    override suspend fun confirm(
        documentId: Uuid,
        signedFile: ByteArray,
        signatory: AuthorizationAgent,
        grants: List<AuthorizationGrant>,
    ): AuthorizationDocument = delegate.confirm(documentId, signedFile, signatory, grants).also(metrics::documentApproved)
}
