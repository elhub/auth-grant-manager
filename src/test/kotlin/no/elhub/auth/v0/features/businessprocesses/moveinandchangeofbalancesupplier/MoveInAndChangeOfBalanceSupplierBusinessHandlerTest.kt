package no.elhub.auth.v0.features.businessprocesses.moveinandchangeofbalancesupplier

import arrow.core.Either
import io.kotest.assertions.arrow.core.shouldBeLeft
import io.kotest.assertions.arrow.core.shouldBeRight
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import no.elhub.auth.common.TRACE_ID_MDC_KEY
import no.elhub.auth.common.auth.AuthorizationParty
import no.elhub.auth.common.auth.PartyType
import no.elhub.auth.common.integrations.DependencyUnavailableException
import no.elhub.auth.common.structuredata.endusers.EndUserAttributes
import no.elhub.auth.common.structuredata.endusers.EndUserResponse
import no.elhub.auth.common.structuredata.endusers.EndUserType
import no.elhub.auth.v0.features.businessprocesses.BusinessProcessError
import no.elhub.auth.v0.features.businessprocesses.common.JwtTokenProvider
import no.elhub.auth.v0.features.businessprocesses.datasharing.Attributes
import no.elhub.auth.v0.features.businessprocesses.datasharing.ProductsResponse
import no.elhub.auth.v0.features.businessprocesses.datasharing.StromprisService
import no.elhub.auth.v0.features.businessprocesses.ediel.EdielEnvironment
import no.elhub.auth.v0.features.businessprocesses.ediel.EdielPartyRedirectResponseDto
import no.elhub.auth.v0.features.businessprocesses.ediel.EdielRedirectUrlsDto
import no.elhub.auth.v0.features.businessprocesses.ediel.EdielService
import no.elhub.auth.v0.features.businessprocesses.structuredata.common.ClientError
import no.elhub.auth.v0.features.businessprocesses.structuredata.endusers.CurrentEndUserNotFoundException
import no.elhub.auth.v0.features.businessprocesses.structuredata.endusers.EndUserLookupException
import no.elhub.auth.v0.features.businessprocesses.structuredata.endusers.EndUsersService
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsApi
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsApiConfig
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsService
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestContainer
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestContainerExtension
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestData.END_USER_ID_1
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestData.END_USER_ID_2
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestData.NON_EXISTING_METERING_POINT
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestData.SHARED_END_USER_ID_1
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.MeteringPointsServiceTestData.VALID_METERING_POINT_1
import no.elhub.auth.v0.features.businessprocesses.structuredata.meteringpoints.meteringPointsServiceHttpClient
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsApi
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsApiConfig
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsService
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsServiceTestContainer
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsServiceTestContainerExtension
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsServiceTestData.INACTIVE_PARTY_ID
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsServiceTestData.NOT_BALANCE_SUPPLIER_PARTY_ID
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.OrganisationsServiceTestData.VALID_PARTY_ID
import no.elhub.auth.v0.features.businessprocesses.structuredata.organisations.organisationsServiceHttpClient
import no.elhub.auth.v0.features.common.toTimeZoneOffsetDateTimeAtStartOfDay
import no.elhub.auth.v0.features.common.todayOslo
import no.elhub.auth.v0.features.documents.AuthorizationDocument
import no.elhub.auth.v0.features.documents.common.CreateDocumentBusinessMeta
import no.elhub.auth.v0.features.documents.common.CreateDocumentBusinessModel
import no.elhub.auth.v0.features.filegenerator.SupportedLanguage
import no.elhub.auth.v0.features.requests.AuthorizationRequest
import no.elhub.auth.v0.features.requests.common.AuthorizationRequestProperty
import no.elhub.auth.v0.features.requests.common.CreateRequestBusinessMeta
import no.elhub.auth.v0.features.requests.common.CreateRequestBusinessModel
import no.elhub.auth.v0.features.requests.create.command.TEXT_VERSION_KEY
import no.elhub.devxp.jsonapi.response.JsonApiResponseResourceObject
import org.slf4j.MDC
import java.io.IOException
import java.util.UUID

private val VALID_PARTY = AuthorizationParty(id = VALID_PARTY_ID, type = PartyType.Organization)
private val NOT_VALID_PARTY = AuthorizationParty(id = "0000", type = PartyType.Organization)
private val NON_EXISTING_PARTY = AuthorizationParty(id = NOT_BALANCE_SUPPLIER_PARTY_ID, type = PartyType.Organization)
private val INACTIVE_PARTY = AuthorizationParty(id = INACTIVE_PARTY_ID, type = PartyType.Organization)
private val AUTHORIZED_PARTY = VALID_PARTY
private val VALID_MOVEIN_DATE = LocalDate(2025, 1, 1)
private val END_USER = AuthorizationParty(id = END_USER_ID_1, type = PartyType.Person)
private val ANOTHER_END_USER = AuthorizationParty(id = END_USER_ID_2, type = PartyType.Person)
private val SHARED_END_USER = AuthorizationParty(id = SHARED_END_USER_ID_1, type = PartyType.Person)

class MoveInAndChangeOfBalanceSupplierBusinessHandlerTest :
    FunSpec({

        extensions(OrganisationsServiceTestContainerExtension, MeteringPointsServiceTestContainerExtension)
        lateinit var organisationsService: OrganisationsService
        lateinit var meteringPointsService: MeteringPointsService
        lateinit var handler: MoveInAndChangeOfBalanceSupplierBusinessHandler

        val stromprisService = mockk<StromprisService>()
        val edielService = mockk<EdielService>()
        val jwtTokenProvider = mockk<JwtTokenProvider>()
        coEvery { jwtTokenProvider.getToken() } returns "token"
        val mockkEndUsersService = mockk<EndUsersService>()

        beforeSpec {
            organisationsService = OrganisationsApi(
                OrganisationsApiConfig(
                    serviceUrl = OrganisationsServiceTestContainer.serviceUrl(),
                ),
                organisationsServiceHttpClient,
                jwtTokenProvider
            )
            meteringPointsService = MeteringPointsApi(
                MeteringPointsApiConfig(
                    serviceUrl = MeteringPointsServiceTestContainer.serviceUrl(),
                ),
                meteringPointsServiceHttpClient,
                jwtTokenProvider
            )
            handler = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = organisationsService,
                meteringPointsService = meteringPointsService,
                stromprisService = stromprisService,
                edielService = edielService,
                edielEnvironment = EdielEnvironment.PRODUCTION,
                validateRedirectUriFeature = true,
                validateBalanceSupplierContractName = false
            )
        }

        beforeTest {
            MDC.put(TRACE_ID_MDC_KEY, UUID.randomUUID().toString())
            clearMocks(edielService, mockkEndUsersService, answers = false, recordedCalls = true)
            coEvery { edielService.getPartyRedirect(any()) } returns Either.Right(
                EdielPartyRedirectResponseDto(
                    redirectUrls = EdielRedirectUrlsDto(
                        production = "https://example.com"
                    )
                )
            )
            coEvery { mockkEndUsersService.getEndUserByMeteringPointId(VALID_METERING_POINT_1) } returns
                EndUserResponse(
                    data = JsonApiResponseResourceObject(
                        id = END_USER_ID_1,
                        type = "end-user",
                        attributes = EndUserAttributes(endUserUniqueId = END_USER_ID_1, endUserType = EndUserType.Person, endUserId = END_USER_ID_1)
                    )
                )
        }

        afterTest {
            MDC.remove(TRACE_ID_MDC_KEY)
        }

        listOf("request", "document").forEach { creation ->
            val services = listOf("MeteringPoints", "Organisations", "Strompris") +
                if (creation == "request") listOf("Ediel") else emptyList()
            services.forEach { service ->
                test("$creation validation propagates $service unavailability") {
                    val unavailableMeteringPoints = mockk<MeteringPointsService>()
                    val unavailableOrganisations = mockk<OrganisationsService>()
                    val unavailableStrompris = mockk<StromprisService>()
                    val unavailableEdiel = mockk<EdielService>()
                    coEvery { unavailableMeteringPoints.getMeteringPointById(any()) } returns Either.Left(ClientError.ServiceUnavailable)
                    coEvery { unavailableOrganisations.getPartyByIdAndPartyType(any(), any()) } returns Either.Left(ClientError.ServiceUnavailable)
                    coEvery { unavailableStrompris.getProductsByOrganizationNumber(any()) } returns Either.Left(ClientError.ServiceUnavailable)
                    coEvery { unavailableEdiel.getPartyRedirect(any()) } returns Either.Left(ClientError.ServiceUnavailable)

                    val handlerWithUnavailableService = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                        endUsersService = mockkEndUsersService,
                        meteringPointsService = if (service == "MeteringPoints") unavailableMeteringPoints else meteringPointsService,
                        organisationsService = if (service == "Organisations") unavailableOrganisations else organisationsService,
                        stromprisService = unavailableStrompris,
                        edielService = if (service == "Ediel") unavailableEdiel else edielService,
                        edielEnvironment = EdielEnvironment.PRODUCTION,
                        validateRedirectUriFeature = true,
                        validateBalanceSupplierContractName = service == "Strompris",
                    )
                    val error = shouldThrow<DependencyUnavailableException> {
                        if (creation == "request") {
                            handlerWithUnavailableService.validateAndReturnRequestCommand(
                                CreateRequestBusinessModel(
                                    authorizedParty = AUTHORIZED_PARTY,
                                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                                    requestedBy = VALID_PARTY,
                                    requestedFrom = ANOTHER_END_USER,
                                    meta = CreateRequestBusinessMeta(
                                        requestedFromName = "From",
                                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                                        requestedForMeteringPointAddress = "addr",
                                        balanceSupplierName = "Supplier",
                                        balanceSupplierContractName = "Contract",
                                        moveInDate = VALID_MOVEIN_DATE,
                                        redirectURI = "https://example.com",
                                    ),
                                )
                            )
                        } else {
                            handlerWithUnavailableService.validateAndReturnDocumentCommand(
                                CreateDocumentBusinessModel(
                                    authorizedParty = AUTHORIZED_PARTY,
                                    documentType = AuthorizationDocument.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                                    requestedBy = VALID_PARTY,
                                    requestedFrom = ANOTHER_END_USER,
                                    meta = CreateDocumentBusinessMeta(
                                        requestedFromName = "From",
                                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                                        requestedForMeteringPointAddress = "addr",
                                        balanceSupplierName = "Supplier",
                                        balanceSupplierContractName = "Contract",
                                        moveInDate = VALID_MOVEIN_DATE,
                                    ),
                                )
                            )
                        }
                    }
                    error.service shouldBe service
                }
            }
        }

        test("request validation allows missing moveInDate") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = null,
                        redirectURI = "https://example.com",
                    ),
                )

            val command = handler.validateAndReturnRequestCommand(model).shouldBeRight()
            command.meta.toRequestMetaAttributes()["moveInDate"] shouldBe null
            command.meta.toRequestMetaAttributes()[TEXT_VERSION_KEY] shouldBe "v1"
        }

        test("request validation fails on future moveInDate") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = todayOslo().plus(DatePeriod(days = 1)),
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.MoveInDateNotBackInTime.message))
        }

        test("request validation allows moveInDate today") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = todayOslo(),
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation fails on not valid redirect URI") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.InvalidRedirectURI.message))
        }

        test("request validation allows missing redirect URI and skips Ediel lookup") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = null,
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
            coVerify(exactly = 0) { edielService.getPartyRedirect(any()) }
        }

        test("request validation fails on blank redirect URI") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "   ",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.InvalidRedirectURI.message))
            coVerify(exactly = 1) { edielService.getPartyRedirect(any()) }
        }

        test("request validation allows redirect URI when host matches Ediel domain") {
            coEvery { edielService.getPartyRedirect(any()) } returns Either.Right(edielRedirectResponse("https://example.com/login"))
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com/callback",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation in test environment uses test URL from Ediel") {
            val handlerWithTestEnvironment = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = organisationsService,
                meteringPointsService = meteringPointsService,
                stromprisService = stromprisService,
                edielService = edielService,
                edielEnvironment = EdielEnvironment.TEST,
                validateRedirectUriFeature = true,
                validateBalanceSupplierContractName = false
            )
            coEvery { edielService.getPartyRedirect(any()) } returns Either.Right(
                edielRedirectResponse(
                    productionRedirectUrl = "https://production.example/login",
                    testRedirectUrl = "https://test.example/login"
                )
            )
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://app.test.example/callback",
                    ),
                )

            handlerWithTestEnvironment.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation skips redirect URI validation when feature toggle is disabled") {
            val mockEdielService = mockk<EdielService>()
            val handlerWithRedirectValidationDisabled = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = organisationsService,
                meteringPointsService = meteringPointsService,
                stromprisService = stromprisService,
                edielService = mockEdielService,
                edielEnvironment = EdielEnvironment.PRODUCTION,
                validateRedirectUriFeature = false,
                validateBalanceSupplierContractName = false
            )
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "not-a-valid-uri",
                    ),
                )

            handlerWithRedirectValidationDisabled.validateAndReturnRequestCommand(model).shouldBeRight()
            coVerify(exactly = 0) { mockEdielService.getPartyRedirect(any()) }
        }

        test("request validation allows redirect URI when host is subdomain of Ediel domain") {
            coEvery { edielService.getPartyRedirect(any()) } returns Either.Right(edielRedirectResponse("https://example.com/login"))
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://app.example.com/callback",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation fails when redirect URI domain does not match Ediel domain") {
            coEvery { edielService.getPartyRedirect(any()) } returns Either.Right(edielRedirectResponse("https://other-domain.example/callback"))
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com/callback",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.RedirectURINotMatchingEdiel.message))
        }

        test("request validation fails on invalid metering point") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = "123",
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.InvalidMeteringPointId.message))
        }

        test("request validation fails on non existing metering point") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = NON_EXISTING_METERING_POINT,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.NotFound(MoveInAndChangeOfBalanceSupplierValidationError.MeteringPointNotFound.message))
        }

        test("request validation passes on not owner registered on the metering point") {
            coEvery { mockkEndUsersService.getEndUserByMeteringPointId(VALID_METERING_POINT_1) } throws CurrentEndUserNotFoundException()
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation fails on end user response not having endUserId") {
            coEvery { mockkEndUsersService.getEndUserByMeteringPointId(VALID_METERING_POINT_1) } returns
                EndUserResponse(
                    data = JsonApiResponseResourceObject(
                        id = END_USER_ID_1,
                        type = "end-user",
                        attributes = EndUserAttributes(endUserUniqueId = END_USER_ID_1, endUserType = EndUserType.Person)
                    )
                )
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Unexpected(MoveInAndChangeOfBalanceSupplierValidationError.UnexpectedError.message))
        }

        test("request validation fails on requestedFrom being owner of metering point") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.RequestedFromIsMeteringPointEndUser.message))
        }

        test("request validation succeeds on requestedFrom not being the owner of the metering point") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = SHARED_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
        }

        test("request validation fails on not valid requested by") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = NOT_VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.InvalidRequestedBy.message))
        }

        test("request validation fails on non existing requested by") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = NON_EXISTING_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.NotFound(MoveInAndChangeOfBalanceSupplierValidationError.RequestedByNotFound.message))
        }

        test("request validation fails on non Active requested by") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = INACTIVE_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Validation(MoveInAndChangeOfBalanceSupplierValidationError.NotActiveRequestedBy.message))
        }

        test("request validation fails with UnexpectedError when a non-validation-specific error happens in metering points service") {
            val mockMeteringPointsService = mockk<MeteringPointsService>()
            coEvery {
                mockMeteringPointsService.getMeteringPointById(
                    any(),
                )
            } returns Either.Left(ClientError.BadRequest)
            val handlerWithMockedService = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = organisationsService,
                meteringPointsService = mockMeteringPointsService,
                stromprisService = stromprisService,
                edielService = edielService,
                edielEnvironment = EdielEnvironment.PRODUCTION,
                validateRedirectUriFeature = true,
                validateBalanceSupplierContractName = false
            )

            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handlerWithMockedService.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Unexpected(MoveInAndChangeOfBalanceSupplierValidationError.UnexpectedError.message))
        }

        test("request validation fails with UnexpectedError when a non-validation-specific error happens in organisations service") {
            val mockOrganisationsService = mockk<OrganisationsService>()
            coEvery {
                mockOrganisationsService.getPartyByIdAndPartyType(
                    any(),
                    any()
                )
            } returns Either.Left(ClientError.ServerError)
            val handlerWithMockedService = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = mockOrganisationsService,
                meteringPointsService = meteringPointsService,
                stromprisService = stromprisService,
                edielService = edielService,
                edielEnvironment = EdielEnvironment.PRODUCTION,
                validateRedirectUriFeature = true,
                validateBalanceSupplierContractName = false
            )

            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handlerWithMockedService.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Unexpected(MoveInAndChangeOfBalanceSupplierValidationError.UnexpectedError.message))
        }

        test("request validation fails with UnexpectedError when a non-validation-specific error happens in end users service") {
            coEvery {
                mockkEndUsersService.getEndUserByMeteringPointId(
                    any()
                )
            } throws EndUserLookupException("EndUsersService returned HTTP 500")

            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model)
                .shouldBeLeft(BusinessProcessError.Unexpected(MoveInAndChangeOfBalanceSupplierValidationError.UnexpectedError.message))
        }

        test("request validation propagates unexpected end user lookup failures") {
            val failure = IOException("End user service unavailable")
            coEvery { mockkEndUsersService.getEndUserByMeteringPointId(any()) } throws failure
            val model = CreateRequestBusinessModel(
                authorizedParty = AUTHORIZED_PARTY,
                requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                requestedBy = VALID_PARTY,
                requestedFrom = ANOTHER_END_USER,
                meta = CreateRequestBusinessMeta(
                    requestedFromName = "From",
                    requestedForMeteringPointId = VALID_METERING_POINT_1,
                    requestedForMeteringPointAddress = "addr",
                    balanceSupplierName = "Supplier",
                    balanceSupplierContractName = "Contract",
                    moveInDate = VALID_MOVEIN_DATE,
                    redirectURI = "https://example.com",
                ),
            )

            val thrown = shouldThrow<IOException> {
                handler.validateAndReturnRequestCommand(model)
            }

            thrown shouldBe failure
        }

        test("strompris service is not called if validateBalanceSupplierContractName is false, assuming all previous validations pass") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handler.validateAndReturnRequestCommand(model).shouldBeRight()
            coVerify(exactly = 0) { stromprisService.getProductsByOrganizationNumber(any()) }
        }

        test("strompris service is called if validateBalanceSupplierContractName is true, assuming all previous validations pass") {
            val mockStromprisService = mockk<StromprisService>()
            coEvery {
                mockStromprisService.getProductsByOrganizationNumber(any())
            } returns Either.Right(
                ProductsResponse(
                    listOf(
                        JsonApiResponseResourceObject(
                            id = "1",
                            type = "product",
                            attributes = Attributes(
                                1,
                                "Contract"
                            )
                        )
                    )
                )
            )
            val handlerWithMockedStromprisService = MoveInAndChangeOfBalanceSupplierBusinessHandler(
                endUsersService = mockkEndUsersService,
                organisationsService = organisationsService,
                meteringPointsService = meteringPointsService,
                stromprisService = mockStromprisService,
                edielService = edielService,
                edielEnvironment = EdielEnvironment.PRODUCTION,
                validateRedirectUriFeature = true,
                validateBalanceSupplierContractName = true
            )
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            handlerWithMockedStromprisService.validateAndReturnRequestCommand(model).shouldBeRight()
            coVerify(exactly = 1) { mockStromprisService.getProductsByOrganizationNumber(any()) }
        }

        test("request produces RequestCommand for valid input") {
            val model =
                CreateRequestBusinessModel(
                    authorizedParty = AUTHORIZED_PARTY,
                    requestType = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateRequestBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                        redirectURI = "https://example.com",
                    ),
                )

            val command = handler.validateAndReturnRequestCommand(model).shouldBeRight()

            command.type shouldBe AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson
            command.validTo shouldBe todayOslo().plus(DatePeriod(days = 28)).toTimeZoneOffsetDateTimeAtStartOfDay()
            command.meta.toRequestMetaAttributes()["moveInDate"] shouldBe VALID_MOVEIN_DATE.toString()
            command.meta.toRequestMetaAttributes()["redirectURI"] shouldBe "https://example.com"
            command.meta.toRequestMetaAttributes()[TEXT_VERSION_KEY] shouldBe "v1"
            command.meta.toRequestMetaAttributes().containsKey("requestedForMeterNumber") shouldBe true
        }

        test("grant properties moveInDate is present and validTo is one year from acceptance") {
            val party = AuthorizationParty(id = "party-1", type = PartyType.Organization)
            val request = AuthorizationRequest.create(
                type = AuthorizationRequest.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                requestedBy = party,
                requestedFrom = party,
                requestedTo = party,
                validTo = todayOslo().toTimeZoneOffsetDateTimeAtStartOfDay(),
            ).copy(
                properties = listOf(
                    AuthorizationRequestProperty(
                        requestId = UUID.randomUUID(),
                        key = "moveInDate",
                        value = "2024-01-01"
                    )
                )
            )

            val properties = handler.getCreateGrantProperties(request)

            properties.meta.getValue("moveInDate") shouldBe "2024-01-01"
            properties.validFrom shouldBe todayOslo()
            properties.validTo shouldBe todayOslo().plus(DatePeriod(years = 1))
        }

        test("document produces DocumentCommand for valid input") {
            val model =
                CreateDocumentBusinessModel(
                    authorizedParty = VALID_PARTY,
                    documentType = AuthorizationDocument.Type.MoveInAndChangeOfBalanceSupplierForPerson,
                    requestedBy = VALID_PARTY,
                    requestedFrom = ANOTHER_END_USER,
                    meta =
                    CreateDocumentBusinessMeta(
                        requestedFromName = "From",
                        requestedForMeteringPointId = VALID_METERING_POINT_1,
                        requestedForMeteringPointAddress = "addr",
                        balanceSupplierName = "Supplier",
                        balanceSupplierContractName = "Contract",
                        moveInDate = VALID_MOVEIN_DATE,
                    ),
                )

            val command = handler.validateAndReturnDocumentCommand(model).shouldBeRight()
            command.meta.toMetaAttributes()["moveInDate"] shouldBe VALID_MOVEIN_DATE.toString()
            command.meta.toMetaAttributes()["language"] shouldBe SupportedLanguage.DEFAULT.code
            command.meta.toMetaAttributes().containsKey("requestedForMeterNumber") shouldBe true
        }
    })

private fun edielRedirectResponse(productionRedirectUrl: String?, testRedirectUrl: String? = null) =
    EdielPartyRedirectResponseDto(
        redirectUrls = EdielRedirectUrlsDto(
            production = productionRedirectUrl,
            test = testRedirectUrl
        )
    )
