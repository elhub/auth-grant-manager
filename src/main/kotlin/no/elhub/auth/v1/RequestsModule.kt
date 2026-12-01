package no.elhub.auth.v1

import io.ktor.server.application.Application
import io.ktor.server.plugins.di.dependencies
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import no.elhub.auth.common.integrations.ediel.EdielRedirectClient
import no.elhub.auth.plugin.tokenAuthorize
import no.elhub.auth.v1.api.requests.routes.route
import no.elhub.auth.v1.common.auth.V1CallerPolicy
import no.elhub.auth.v1.common.metrics.RequestRepositoryMetricsDecorator
import no.elhub.auth.v1.features.requests.CreateRequestHandler
import no.elhub.auth.v1.features.requests.GetRequestHandler
import no.elhub.auth.v1.features.requests.ListRequestsHandler
import no.elhub.auth.v1.features.requests.UpdateRequestHandler
import no.elhub.auth.v1.features.requests.creation.ChangeOfEnergySupplierRequestHandler
import no.elhub.auth.v1.features.requests.creation.EnergySupplierFrameworkAgreementRequestHandler
import no.elhub.auth.v1.features.requests.creation.MoveInAndChangeOfEnergySupplierRequestHandler
import no.elhub.auth.v1.features.requests.creation.RedirectUriValidator
import no.elhub.auth.v1.repositories.ExposedRequestRepository
import no.elhub.auth.v1.repositories.RequestRepository
import no.elhub.auth.v0.features.common.party.PartyService as AgentService
import no.elhub.auth.v1.requesthandlers.frameworkagreement.EnergySupplierFrameworkAgreementRequestHandler as FrameworkAgreementHandlerImplementation
import no.elhub.auth.v1.requesthandlers.movein.MoveInAndChangeOfEnergySupplierRequestHandler as MoveInHandlerImplementation
import no.elhub.auth.v1.requesthandlers.supplierchange.ChangeOfEnergySupplierRequestHandler as SupplierChangeHandlerImplementation

const val V1_REQUESTS_PATH = "/access/v1/authorization-requests"

fun Application.requestsModule() {
    if (!environment.config.propertyOrNull("v1.enabled")?.getString().toBoolean()) {
        return
    }

    dependencies {
        provide<RequestRepository> { RequestRepositoryMetricsDecorator(ExposedRequestRepository(resolve(), resolve()), resolve()) }
        provide<ChangeOfEnergySupplierRequestHandler> {
            SupplierChangeHandlerImplementation(resolve(), resolve(), resolve())
        }
        provide<MoveInAndChangeOfEnergySupplierRequestHandler> {
            MoveInHandlerImplementation(resolve(), resolve(), resolve())
        }
        provide<EnergySupplierFrameworkAgreementRequestHandler> { FrameworkAgreementHandlerImplementation(resolve()) }
        provide<RedirectUriValidator> {
            RedirectUriValidator(
                edielRedirectClient = resolve<EdielRedirectClient>(),
            )
        }
        provide<CreateRequestHandler> { CreateRequestHandler(resolve(), resolve(), resolve(), resolve(), resolve(), resolve()) }
        provide<GetRequestHandler> { GetRequestHandler(resolve()) }
        provide<ListRequestsHandler> { ListRequestsHandler(resolve()) }
        provide<UpdateRequestHandler> { UpdateRequestHandler(resolve(), resolve()) }
    }

    val createHandler: CreateRequestHandler by dependencies
    val getHandler: GetRequestHandler by dependencies
    val listHandler: ListRequestsHandler by dependencies
    val updateHandler: UpdateRequestHandler by dependencies
    val agentService: AgentService by dependencies
    routing {
        tokenAuthorize(V1CallerPolicy) {
            route(V1_REQUESTS_PATH) {
                route(agentService, createHandler)
                route(getHandler)
                route(listHandler)
                route(updateHandler)
            }
        }
    }
}
