package no.elhub.auth.common.integrations

class DependencyUnavailableException(val service: String) :
    RuntimeException("$service is temporarily unavailable")
