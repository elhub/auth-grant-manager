import no.elhub.auth.utils.generateSelfSignedCertificate
import no.elhub.auth.utils.validateJsonSchemas
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.testing.Test

plugins {
    alias(libs.plugins.elhub.gradle.plugin)
    alias(libs.plugins.ktor.plugin)
    alias(libs.plugins.kotlin.plugin.serialization)
    alias(libs.plugins.ksp.plugin)
    alias(libs.plugins.gradle.docker)
    alias(libs.plugins.openapi.generator.plugin)
}

dependencies {
    // Ktor
    implementation(libs.bundles.ktor)
    constraints {
        listOf(
            "io.netty:netty-buffer",
            "io.netty:netty-codec-base",
            "io.netty:netty-codec-compression",
            "io.netty:netty-codec-http",
            "io.netty:netty-codec-http2",
            "io.netty:netty-common",
            "io.netty:netty-handler",
            "io.netty:netty-resolver",
            "io.netty:netty-transport",
            "io.netty:netty-transport-classes-epoll",
            "io.netty:netty-transport-classes-kqueue",
            "io.netty:netty-transport-native-epoll",
            "io.netty:netty-transport-native-kqueue",
            "io.netty:netty-transport-native-unix-common",
        ).forEach { artifact ->
            implementation("$artifact:4.2.10.Final") {
                because("CVE-2026-33870. Should be fixed in future Ktor versions >= 3.4.2.")
            }
        }
    }
    implementation(libs.bundles.functional.programming)
    // Serialization
    implementation(libs.bundles.serialization)
    // Database
    implementation(libs.bundles.database)
    // Documentation
    implementation(libs.bundles.documentation)
    // PDF generation and signing
    implementation(libs.bundles.pdf.generation)
    implementation(libs.bouncycastle.bcprov)
    implementation(libs.bouncycastle.bcpkix)
    implementation(libs.itext.sign)
    implementation(libs.itext.bouncy.castle.adapter)
    // Observability
    implementation(libs.bundles.logging)
    implementation(libs.bundles.monitoring)
    // JSON validation
    implementation(libs.json.skema)
    implementation(libs.elhub.jsonapi)
    implementation(libs.auth.pdp.plugin)
    // Feature toggles
    implementation(libs.unleash.client)
    // Unit Testing
    testImplementation(testFixtures(libs.elhub.jsonapi))
    testImplementation(libs.database.postgresql)
    testImplementation(libs.test.mockk)
    testImplementation(libs.bundles.functional.programming)
    testImplementation(libs.test.ktor.server.test.host)
    testImplementation(libs.ktor.client.mock)
    testImplementation(libs.test.kotest.runner.junit5)
    testImplementation(libs.test.kotest.assertions.arrow)
    testImplementation(libs.test.kotest.assertions.core)
    testImplementation(libs.test.kotest.assertions.json)
    testImplementation(libs.test.testcontainers)
    testImplementation(libs.test.testcontainers.postgres)
    testImplementation(libs.test.mybatis)
    testImplementation(libs.test.verapdf.validation.model)
    // EU DSS (https://github.com/esig/dss) used as a reference PAdES implementation in tests
    testImplementation(platform(libs.test.dss.bom))
    testImplementation(libs.bundles.test.dss)
}

application {
    mainClass.set("io.ktor.server.netty.EngineMain")
    val isDevelopment: Boolean = project.ext.has("development")
    applicationDefaultJvmArgs = listOf("-Dio.ktor.development=$isDevelopment")
}

val dbUsername = System.getenv("DB_USERNAME")?.takeIf { it.isNotBlank() } ?: "admin"
val dbPassword = System.getenv("DB_PASSWORD")?.takeIf { it.isNotBlank() } ?: "admin"

val certDir = layout.buildDirectory.dir("tmp/test-certs")
val testCertPath = certDir.map { it.file("elhub/self-signed-cert.pem").asFile.path }
val intermediateCertPath = certDir.map { it.file("elhub/intermediate-cert.pem").asFile.path }
val testKeyPath = certDir.map { it.file("elhub/self-signed-key.pem").asFile.path }
val bankIdDirPath = certDir.map { it.dir("bankid/certs").asFile.path }

dockerCompose {
    createNested("services").apply {
        useComposeFiles.set(listOf("docker-compose.yaml"))
        environment.putAll(
            mapOf(
                "DB_USERNAME" to dbUsername,
                "DB_PASSWORD" to dbPassword,
                "PRIVATE_KEY_PATH" to testKeyPath.get(),
            ),
        )
    }
}

openApiValidate {
    inputSpec.set(file("$projectDir/src/main/resources/static/openapi.yaml"))
    recommend = true
}

tasks.register("generateTestCerts") {
    group = "build setup"
    description = "Generates self-signed certificates for local development to be used in document signing and verification."
    doLast {
        generateSelfSignedCertificate(certDir.get().asFile.path)
    }
}

tasks.register("validateJsonSchemas") {
    group = "build setup"
    description = "Does some stuff"
    doLast {
        validateJsonSchemas("src/main/resources/static/schemas")
    }
}

tasks.withType<Test>().configureEach {
    // Run AWT-dependent PDF validation in headless mode so tests work without an X server
    systemProperty("java.awt.headless", "true")
}

tasks.register<JavaExec>("generatePdf") {
    group = "pdf"
    description = "Generates sample PDFs for visual inspection (use -Pdocument=<name> and -Planguage=<nb|nn|en> to select options)."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("no.elhub.auth.common.documents.pdf.PdfPreviewKt")
    systemProperty("java.awt.headless", "true")
    args(
        providers.gradleProperty("document").orElse("all").get(),
        layout.buildDirectory
            .dir("generated-pdfs")
            .get()
            .asFile.absolutePath,
        providers.gradleProperty("language").orElse("nb").get(),
    )
}

tasks.named("test").configure {
    dependsOn(tasks.named("generateTestCerts"))
    dependsOn(tasks.named("openApiValidate"))
    dependsOn(tasks.named("validateJsonSchemas"))
}

tasks.register<Exec>("liquibaseUpdate") {
    group = "database"
    description = "Runs Liquibase update using the CLI."
    dependsOn("servicesComposeUp")

    environment("APP_USERNAME", "app")
    environment("APP_PASSWORD", "app")

    commandLine(
        "liquibase",
        "--url=jdbc:postgresql://localhost:5432/auth",
        "--username=$dbUsername",
        "--password=$dbPassword",
        "--driver=org.postgresql.Driver",
        "--changeLogFile=db/db-changelog.yaml",
        "update",
    )
}

tasks.named("liquibaseUpdate").configure {
    dependsOn(tasks.named("servicesComposeUp"))
}

val localEnvVars =
    mapOf(
        "JDBC_URL" to "jdbc:postgresql://localhost:5432/auth",
        "APP_USERNAME" to "app",
        "APP_PASSWORD" to "app",
        "MUSTACHE_RESOURCE_PATH" to "templates",
        "VAULT_URL" to "http://localhost:8200/v1/transit",
        "VAULT_KEY" to "test-key",
        "VAULT_TOKEN_PATH" to "src/test/resources/vault_token_mock.txt",
        "PATH_TO_SIGNING_CERTIFICATE" to testCertPath.get(),
        "PATH_TO_INTERMEDIATE_CERTIFICATE" to intermediateCertPath.get(),
        "PATH_TO_BANKID_ROOT_CERTIFICATES_DIR" to bankIdDirPath.get(),
        "PATH_TO_TSA_ROOT_CERTIFICATES_DIR" to bankIdDirPath.get(),
        "AUTH_PERSONS_URL" to "https://auth-persons.test9.elhub.cloud",
        "PDP_BASE_URL" to "https://auth-policy-decision-point.test9.elhub.cloud",
        "PDP_IDP_CLIENT_ID" to "clientId",
        "PDP_IDP_CLIENT_SECRET" to "clientSecret",
        "STRUCTURE_DATA_METERING_POINTS_SERVICE_URL" to "http://localhost:8083",
        "STRUCTURE_DATA_METERING_POINTS_SERVICE_IDP_CLIENT_ID" to "clientId",
        "STRUCTURE_DATA_METERING_POINTS_SERVICE_IDP_CLIENT_SECRET" to "clientSecret",
        "STRUCTURE_DATA_ORGANISATIONS_SERVICE_HOST" to "http://localhost:8082",
        "STRUCTURE_DATA_ORGANISATIONS_SERVICE_IDP_CLIENT_ID" to "clientId",
        "STRUCTURE_DATA_ORGANISATIONS_SERVICE_IDP_CLIENT_SECRET" to "clientSecret",
        "STRUCTURE_DATA_END_USERS_SERVICE_URL" to "http://localhost:8084",
        "STRUCTURE_DATA_END_USERS_SERVICE_IDP_CLIENT_ID" to "clientId",
        "STRUCTURE_DATA_END_USERS_SERVICE_IDP_CLIENT_SECRET" to "clientSecret",
        "USE_PDF_TEST_NOTICE" to "true",
        "STROMPRIS_SERVICE_URL" to "",
        "STROMPRIS_SERVICE_IDP_CLIENT_ID" to "",
        "STROMPRIS_SERVICE_IDP_CLIENT_SECRET" to "",
        "IDP_TOKEN_URL" to "https://idp.test9.elhub.cloud/realms/internal-services/protocol/openid-connect/token",
        "VALIDATE_CONTRACT_NAME_FEATURE" to "false",
        "EDIEL_ENV" to "test",
        "EDIEL_USERNAME" to "test",
        "EDIEL_PASSWORD" to "test",
        "EDIEL_SERVICE_URL" to "https://ws.qa1.ediel.no/api/",
        "V1_ENABLED" to "true",
    )

tasks.named<JavaExec>("run").configure {
    dependsOn("generateTestCerts", "servicesComposeUp", "liquibaseUpdate")
    localEnvVars.forEach { (key, value) -> environment(key, value) }
}

dependencyCheck {
    nvd {
        datafeedUrl = "https://owasp.elhub.cloud"
    }
}
