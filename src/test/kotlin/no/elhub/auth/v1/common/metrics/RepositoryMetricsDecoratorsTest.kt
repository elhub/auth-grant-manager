package no.elhub.auth.v1.common.metrics

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.serialization.json.JsonObject
import no.elhub.auth.v1.common.auth.AgentType
import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.domain.AuthorizationDocument
import no.elhub.auth.v1.domain.AuthorizationDocumentType
import no.elhub.auth.v1.domain.AuthorizationRequest
import no.elhub.auth.v1.domain.MeteringPointId
import no.elhub.auth.v1.domain.ResourceConstraint
import no.elhub.auth.v1.domain.TextLanguage
import no.elhub.auth.v1.domain.requests.AuthorizationRequestTypeDetails
import no.elhub.auth.v1.repositories.DocumentRepository
import no.elhub.auth.v1.repositories.RepositoryWriteError
import no.elhub.auth.v1.repositories.RequestRepository
import kotlin.time.Instant
import kotlin.uuid.Uuid

class RepositoryMetricsDecoratorsTest : FunSpec({
    val supplier = AuthorizationAgent("7080005053246", AgentType.OrganizationEntity)
    val principal = AuthorizationAgent("999888771", AgentType.Organization)
    val person = AuthorizationAgent("person-1", AgentType.Person)
    val request = AuthorizationRequest.create(
        requestedBy = supplier,
        requestedPrincipal = principal,
        requestedOf = person,
        details = AuthorizationRequestTypeDetails.ChangeOfEnergySupplierForOrganization(
            ResourceConstraint.MeteringPoints(setOf(MeteringPointId.create("707057500000000001"))),
        ),
        validTo = Instant.parse("2100-01-01T00:00:00Z"),
        meta = JsonObject(emptyMap()),
        externalReference = null,
        redirectUri = null,
    )
    val document = AuthorizationDocument.new(
        documentType = AuthorizationDocumentType.EnergySupplierFrameworkAgreement,
        requestedScopes = emptyList(),
        externalReference = null,
        meta = JsonObject(emptyMap()),
        validTo = Instant.parse("2100-01-01T00:00:00Z"),
        requestedBy = supplier,
        requestedPrincipal = principal,
        requestedOf = person,
        pdfBytes = byteArrayOf(1),
    )
    val documentId = Uuid.parse(document.id)

    lateinit var registry: SimpleMeterRegistry
    lateinit var requests: RequestRepository
    lateinit var documents: DocumentRepository
    lateinit var decoratedRequests: RequestRepository
    lateinit var decoratedDocuments: DocumentRepository

    beforeTest {
        registry = SimpleMeterRegistry()
        requests = mockk()
        documents = mockk()
        val metrics = V1AuthorizationEventMetrics(registry)
        decoratedRequests = RequestRepositoryMetricsDecorator(requests, metrics)
        decoratedDocuments = DocumentRepositoryMetricsDecorator(documents, metrics)
    }

    fun count(name: String, type: Enum<*>, state: MetricState) =
        registry.find(name).tags("requested_by", supplier.id, "type", type.name, "state", state.label).counter()?.count() ?: 0.0

    fun requestCount(state: MetricState) = count(REQUEST_EVENTS_METRIC, request.requestType, state)

    fun documentCount(state: MetricState) = count(DOCUMENT_EVENTS_METRIC, document.documentType, state)

    test("counts created, approved and rejected requests per supplier and type") {
        coEvery { requests.insert(request) } returns request
        coEvery { requests.accept(request.id, emptyList(), TextLanguage.NB) } returns request
        coEvery { requests.reject(request.id, TextLanguage.NB) } returns request

        decoratedRequests.insert(request) shouldBeSameInstanceAs request
        decoratedRequests.accept(request.id, emptyList(), TextLanguage.NB) shouldBeSameInstanceAs request
        decoratedRequests.reject(request.id, TextLanguage.NB) shouldBeSameInstanceAs request

        requestCount(MetricState.Created) shouldBe 1.0
        requestCount(MetricState.Approved) shouldBe 1.0
        requestCount(MetricState.Rejected) shouldBe 1.0
    }

    test("counts created and approved documents per supplier and type") {
        coEvery { documents.insert(document) } returns document
        coEvery { documents.confirm(documentId, any(), person, emptyList()) } returns document

        decoratedDocuments.insert(document) shouldBeSameInstanceAs document
        decoratedDocuments.confirm(documentId, byteArrayOf(2), person, emptyList()) shouldBeSameInstanceAs document

        documentCount(MetricState.Created) shouldBe 1.0
        documentCount(MetricState.Approved) shouldBe 1.0
    }

    test("does not count failed writes") {
        val error = RepositoryWriteError.ConflictError("conflict")
        coEvery { requests.insert(any()) } throws error
        coEvery { requests.accept(any(), any(), any()) } throws error
        coEvery { requests.reject(any(), any()) } throws error
        coEvery { documents.insert(any()) } throws error
        coEvery { documents.confirm(any(), any(), any(), any()) } throws error

        shouldThrow<RepositoryWriteError.ConflictError> { decoratedRequests.insert(request) }
        shouldThrow<RepositoryWriteError.ConflictError> { decoratedRequests.accept(request.id, emptyList(), TextLanguage.NB) }
        shouldThrow<RepositoryWriteError.ConflictError> { decoratedRequests.reject(request.id, TextLanguage.NB) }
        shouldThrow<RepositoryWriteError.ConflictError> { decoratedDocuments.insert(document) }
        shouldThrow<RepositoryWriteError.ConflictError> { decoratedDocuments.confirm(documentId, byteArrayOf(2), person, emptyList()) }

        registry.meters shouldBe emptyList()
    }

    test("passes reads through without counting") {
        coEvery { requests.find(request.id) } returns request
        coEvery { documents.find(documentId) } returns document

        decoratedRequests.find(request.id) shouldBeSameInstanceAs request
        decoratedDocuments.find(documentId) shouldBeSameInstanceAs document

        registry.meters shouldBe emptyList()
    }
})
