package no.elhub.auth.v1.api.common

import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.routing.Routing
import io.ktor.server.testing.ApplicationTestBuilder
import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.common.auth.AuthorizedCaller
import no.elhub.auth.v1.common.auth.AuthorizedCallerKey
import no.elhub.auth.v0.setupAppWith as setupApp

internal fun ApplicationTestBuilder.setupAppWith(
    actor: AuthorizationAgent,
    principal: AuthorizationAgent = actor,
    routingConfig: Routing.() -> Unit,
) {
    application {
        val injectCaller = createApplicationPlugin("InjectAuthorizedCaller") {
            onCall { call -> call.attributes.put(AuthorizedCallerKey, AuthorizedCaller(actor, principal)) }
        }
        install(injectCaller)
    }
    setupApp(routingConfig = routingConfig)
}
