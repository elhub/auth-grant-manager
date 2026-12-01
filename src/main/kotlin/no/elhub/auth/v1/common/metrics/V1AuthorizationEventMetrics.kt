package no.elhub.auth.v1.common.metrics

import io.micrometer.core.instrument.MeterRegistry
import no.elhub.auth.v1.domain.AuthorizationDocument
import no.elhub.auth.v1.domain.AuthorizationRequest

const val REQUEST_EVENTS_METRIC = "access_v1_authorization_request_events"
const val DOCUMENT_EVENTS_METRIC = "access_v1_authorization_document_events"

/**
 * Counts request and document events per `requestedBy` (the energy supplier's GLN).
 * Call only after the change has been committed, so rolled-back writes are never counted.
 */
class V1AuthorizationEventMetrics(private val registry: MeterRegistry) {
    fun requestCreated(request: AuthorizationRequest) = request.increment(MetricState.Created)

    fun requestApproved(request: AuthorizationRequest) = request.increment(MetricState.Approved)

    fun requestRejected(request: AuthorizationRequest) = request.increment(MetricState.Rejected)

    fun documentCreated(document: AuthorizationDocument) = document.increment(MetricState.Created)

    fun documentApproved(document: AuthorizationDocument) = document.increment(MetricState.Approved)

    private fun AuthorizationRequest.increment(state: MetricState) =
        increment(REQUEST_EVENTS_METRIC, requestedBy.id, requestType, state)

    private fun AuthorizationDocument.increment(state: MetricState) =
        increment(DOCUMENT_EVENTS_METRIC, requestedBy.id, documentType, state)

    private fun increment(name: String, requestedBy: String, type: Enum<*>, state: MetricState) =
        registry.counter(name, "requested_by", requestedBy, "type", type.name, "state", state.label).increment()
}
