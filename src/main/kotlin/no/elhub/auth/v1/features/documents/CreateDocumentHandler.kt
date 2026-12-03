package no.elhub.auth.v1.features.documents

import no.elhub.auth.common.documents.pdf.PdfGenerator
import no.elhub.auth.common.documents.pdf.PdfSigner
import no.elhub.auth.v1.api.common.errors.InputError
import no.elhub.auth.v1.common.AuthorizationRulesService
import no.elhub.auth.v1.common.auth.AuthorizationAgent
import no.elhub.auth.v1.domain.AuthorizationDocument
import no.elhub.auth.v1.domain.DocumentLanguage
import no.elhub.auth.v1.domain.documents.DocumentSpecification
import no.elhub.auth.v1.features.documents.creation.ChangeOfEnergySupplierDocumentHandler
import no.elhub.auth.v1.features.documents.creation.DocumentCreationContext
import no.elhub.auth.v1.features.documents.creation.EnergySupplierFrameworkAgreementDocumentHandler
import no.elhub.auth.v1.features.documents.creation.MoveInAndChangeOfEnergySupplierDocumentHandler
import no.elhub.auth.v1.features.documents.creation.validateDocumentCreationAgents
import no.elhub.auth.v1.repositories.DocumentRepository
import org.slf4j.LoggerFactory

class CreateDocumentHandler(
    private val changeOfEnergySupplierHandler: ChangeOfEnergySupplierDocumentHandler,
    private val moveInAndChangeOfEnergySupplierHandler: MoveInAndChangeOfEnergySupplierDocumentHandler,
    private val energySupplierFrameworkAgreementHandler: EnergySupplierFrameworkAgreementDocumentHandler,
    private val pdfGenerator: PdfGenerator,
    private val pdfSigner: PdfSigner,
    private val documentRepository: DocumentRepository,
    private val authorizationRulesService: AuthorizationRulesService,
) {
    private val logger = LoggerFactory.getLogger(CreateDocumentHandler::class.java)

    suspend fun createAuthorizationDocument(
        specification: DocumentSpecification,
        externalReference: String?,
        requestedBy: AuthorizationAgent,
        requestedPrincipal: AuthorizationAgent,
        requestedOf: AuthorizationAgent,
        language: DocumentLanguage,
    ): AuthorizationDocument {
        validateDocumentCreationAgents(
            documentType = specification.documentType,
            requestedBy = requestedBy,
            requestedPrincipal = requestedPrincipal,
            requestedOf = requestedOf,
        )
        validateActOnBehalfOf(requestedOf, requestedPrincipal)
        val context = DocumentCreationContext(
            requestedBy = requestedBy,
            requestedPrincipal = requestedPrincipal,
            requestedOf = requestedOf,
            language = language,
            externalReference = externalReference,
        )
        val details = when (specification) {
            is DocumentSpecification.ChangeOfEnergySupplierForOrganization ->
                changeOfEnergySupplierHandler.prepare(specification, context)

            is DocumentSpecification.MoveInAndChangeOfEnergySupplierForOrganization ->
                moveInAndChangeOfEnergySupplierHandler.prepare(specification, context)

            is DocumentSpecification.EnergySupplierFrameworkAgreement ->
                energySupplierFrameworkAgreementHandler.prepare(specification, context)
        }
        val pdfBytes = pdfSigner.sign(pdfGenerator.generate(details.pdfContent))

        val document = AuthorizationDocument.create(
            specification = specification,
            externalReference = externalReference,
            meta = details.meta,
            validTo = details.validTo,
            requestedBy = requestedBy,
            requestedPrincipal = requestedPrincipal,
            requestedOf = requestedOf,
            pdfBytes = pdfBytes,
        )
        val savedDocument = documentRepository.insert(document)
        logger.info("event=authorization_document_created id={} type={}", savedDocument.id, savedDocument.documentType)
        return savedDocument
    }

    private suspend fun validateActOnBehalfOf(
        requestedOf: AuthorizationAgent,
        requestedPrincipal: AuthorizationAgent,
    ) {
        if (!authorizationRulesService.canActOnBehalfOf(requestedOf, requestedPrincipal)) {
            throw InputError.RequestedOfRequestedPrincipalMismatch()
        }
    }
}
