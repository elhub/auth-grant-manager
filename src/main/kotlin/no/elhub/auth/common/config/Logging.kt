package no.elhub.auth.common.config

import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import no.elhub.auth.common.TRACE_ID_MDC_KEY
import no.elhub.auth.common.api.openapi.API_PATH_OPENAPI
import no.elhub.auth.v1.common.auth.AuthorizedCallerKey
import org.slf4j.event.Level

fun Application.configureLogging() {
    val excludedPaths = listOf(
        "/health",
        "/metrics",
        "/$API_PATH_OPENAPI",
    )
    install(CallLogging) {
        level = Level.INFO
        callIdMdc(TRACE_ID_MDC_KEY)
        mdc("agent") { call ->
            call.request.headers["User-Agent"].orEmpty()
        }
        filter { call ->
            excludedPaths.none { prefix -> call.request.path().startsWith(prefix) }
        }
        format { call ->
            val status = call.response.status()?.value.toString()
            val method = call.request.httpMethod.value
            val uri = call.request.path()
            val durationMs = call.processingTimeMillis()
            val message = "status=$status method=$method uri=$uri durationMs=$durationMs"
            val (actor, principal) = call.attributes.getOrNull(AuthorizedCallerKey) ?: return@format message
            "actor=${actor.type}:${actor.id} principal=${principal.type}:${principal.id} $message"
        }
    }
}
