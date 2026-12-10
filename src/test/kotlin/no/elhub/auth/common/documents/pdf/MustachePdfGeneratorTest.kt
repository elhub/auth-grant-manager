package no.elhub.auth.common.documents.pdf

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.datetime.LocalDate
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition

class MustachePdfGeneratorTest : FunSpec({
    test("generates person and organization PDFs through the shared change-of-supplier model") {
        val content: List<AuthorizationDocumentPdfContent.ChangeOfBalanceSupplier> =
            listOf(
                changeOfSupplierContent(),
                organizationChangeOfSupplierContent(),
                organizationMoveInContent(PdfLanguage.NB, LocalDate(2026, 5, 1)),
            )

        content.map { generator(useTestPdfNotice = false).generate(it) }.size shouldBe 3
    }

    test("generates change of supplier PDF directly from common content") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForPerson(
                language = PdfLanguage.EN,
                customerName = "Hillary Orr",
                meteringPoints = listOf(
                    MeteringPointPdfContent(
                        address = "Example Street 1, 1234 Oslo",
                        id = "123456789012345678",
                        meterNumber = "123456789",
                    ),
                ),
                balanceSupplierName = "Jami Wade",
                balanceSupplierContractName = "Selena Chandler",
            )
        )

        pdfText(pdf) shouldContain "Hillary Orr"
        pdfText(pdf) shouldContain "Confirm electricity supply agreement"
        pdfText(pdf) shouldContain "you confirm that you have accepted"
        pdfText(pdf) shouldContain "agreement referenced above."
        pdfText(pdf) shouldContain "Electricity supply agreement: Selena Chandler"
        pdfText(pdf) shouldContain "Electricity supplier: Jami Wade"
        pdfText(pdf) shouldNotContain "on behalf of the organization"
        pdfLanguage(pdf) shouldBe "en-US"
        pdfAuthor(pdf) shouldBe "Elhub AS"
    }

    test("generates move-in PDF and formats move-in date") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.MoveInAndChangeOfBalanceSupplierForPerson(
                language = PdfLanguage.NB,
                customerName = "Alberto Balsalm",
                meteringPoints = listOf(MeteringPointPdfContent("Address 1", "Meter123", "123456789")),
                balanceSupplierName = "Greatest Balance Supplier of all",
                balanceSupplierContractName = "Contract Name",
                moveInDate = LocalDate(2024, 1, 1),
            )
        )

        val text = pdfText(pdf)
        text shouldContain "Alberto Balsalm"
        text shouldContain "01.01.2024"
        text shouldContain "Greatest Balance Supplier of all"
        text shouldContain "Ved å signere dette dokumentet bekrefter du at du har inngått strømavtalen"
        text shouldNotContain "på vegne av organisasjonen"
        pdfLanguage(pdf) shouldBe "nb-NO"
    }

    test("preserves the production hyphen in every person move-in title") {
        val expectedTitles =
            mapOf(
                PdfLanguage.NB to "Avtalebekreftelse - Innflytting og leverandørskifte",
                PdfLanguage.NN to "Stadfest straumavtale - Innflytting og leverandørskifte",
                PdfLanguage.EN to "Confirm electricity supply agreement - Move-in and change of supplier",
            )

        expectedTitles.forEach { (language, title) ->
            val pdf = generator(useTestPdfNotice = false).generate(personMoveInContent(language))

            pdfText(pdf) shouldContain title
        }
    }

    test("generates a change-of-supplier PDF with organization signing confirmation") {
        val pdf = generator(useTestPdfNotice = false).generate(
            organizationChangeOfSupplierContent()
        )

        val text = pdfText(pdf)
        text shouldContain "Avtalebekreftelse - Leverandørskifte"
        text shouldContain "Navn AS"
        text shouldContain "Organisasjonsnummer: 100 010 001"
        text shouldContain "Bjørkeveien 18C, 0168 Oslo"
        text shouldContain "Norgesstrøm"
        text shouldContain "Avtalereferanse: ABC123"
        text shouldContain "på vegne av organisasjonen"
        text shouldContain "nødvendig fullmakt"
    }

    test("generates every metering point in an organization PDF") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForOrganisation(
                language = PdfLanguage.EN,
                organizationName = "Navn AS",
                organizationNumber = "100 010 001",
                meteringPoints = listOf(
                    MeteringPointPdfContent(
                        address = "Example Street 3, 0000 Example City",
                        id = "707057500000000001",
                        meterNumber = "meter-1",
                    ),
                    MeteringPointPdfContent(
                        address = "Other Street 4, 0001 Other City",
                        id = "707057500000000002",
                        meterNumber = "meter-2",
                    ),
                ),
                balanceSupplierName = "Norgesstrøm",
                agreementReference = "ABC123",
            )
        )

        val text = pdfText(pdf)
        text shouldContain "Example Street 3, 0000 Example City"
        text shouldContain "707057500000000001"
        text shouldContain "meter-1"
        text shouldContain "Other Street 4, 0001 Other City"
        text shouldContain "707057500000000002"
        text shouldContain "meter-2"
    }

    test("generates every metering point in an organization move-in PDF") {
        val content = organizationMoveInContent(PdfLanguage.NB, LocalDate(2026, 5, 1)).copy(
            meteringPoints = listOf(
                MeteringPointPdfContent("Example Street 3, 0000 Example City", "707057500000000001", "meter-1"),
                MeteringPointPdfContent("Other Street 4, 0001 Other City", "707057500000000002", "meter-2"),
            ),
        )
        val pdf = generator(useTestPdfNotice = false).generate(content)

        val text = pdfText(pdf)
        text shouldContain "Example Street 3, 0000 Example City"
        text shouldContain "707057500000000001"
        text shouldContain "meter-1"
        text shouldContain "Other Street 4, 0001 Other City"
        text shouldContain "707057500000000002"
        text shouldContain "meter-2"
    }

    test("renders the metering point section after agreement information") {
        val contents = listOf(
            organizationChangeOfSupplierContent(),
            organizationMoveInContent(PdfLanguage.NB, LocalDate(2026, 5, 1)),
        )
        val heading = "Avtalebekreftelsen gjelder for følgende strømmålere"
        val address = "Bjørkeveien 18C, 0168 Oslo"
        val meteringPointId = "Målepunkt-ID: 707057500047917289"
        val meterNumber = "Målernummer: 57390234"

        contents.forEach { content ->
            val pdf = generator(useTestPdfNotice = false).generate(content)
            val text = pdfText(pdf)

            text shouldContain heading
            text shouldContain address
            text shouldContain meteringPointId
            text shouldContain meterNumber
            (text.indexOf("Elhubs hjemmeside.") < text.indexOf(heading)) shouldBe true
            (text.indexOf(heading) < text.indexOf(address)) shouldBe true
            (text.indexOf(address) < text.indexOf(meteringPointId)) shouldBe true
            (text.indexOf(meteringPointId) < text.indexOf(meterNumber)) shouldBe true
            val addressFontNames = pdfFontNamesFor(pdf, address)
            addressFontNames.shouldNotBeEmpty()
            addressFontNames.forEach { it shouldContain "Bold" }
        }
    }

    test("localizes the metering point section heading") {
        val expectedHeadings = mapOf(
            PdfLanguage.NB to "Avtalebekreftelsen gjelder for følgende strømmålere",
            PdfLanguage.NN to "Avtalestadfestinga gjeld for følgjande straummålarar",
            PdfLanguage.EN to "This agreement confirmation applies to the following metering points",
        )

        expectedHeadings.forEach { (language, heading) ->
            val content = organizationChangeOfSupplierContent(language)
            val pdf = generator(useTestPdfNotice = false).generate(content)

            pdfText(pdf) shouldContain heading
        }
    }

    test("generates a move-in PDF for an organization with a localized date") {
        val pdf = generator(useTestPdfNotice = false).generate(
            organizationMoveInContent(PdfLanguage.NB, LocalDate(2026, 5, 1))
        )

        val text = pdfText(pdf)
        text shouldContain "Avtalebekreftelse - Innflytting og leverandørskifte"
        text shouldContain "Kunde: Navn AS"
        text shouldContain "Organisasjonsnummer: 100 010 001"
        text shouldContain "Avtalereferanse: ABC123"
        text shouldContain "Innflyttingsdato: 01.05.2026"
        text shouldContain "på vegne av organisasjonen"
        text shouldContain "må forespørselen bekreftes innen"
        text.replace(Regex("\\s+"), " ") shouldContain "4 uker."
        text shouldContain "Dette dokumentet vil være tilgjengelig for strømkunden på Elhub Min Side."
        text shouldContain "strømavtaler finnes på Elhubs hjemmeside."
        pdfLanguage(pdf) shouldBe "nb-NO"
    }

    test("omits an absent agreement reference from organization PDFs") {
        val changeOfSupplierPdf =
            generator(useTestPdfNotice = false).generate(
                organizationChangeOfSupplierContent().copy(agreementReference = null)
            )
        val moveInPdf =
            generator(useTestPdfNotice = false).generate(
                organizationMoveInContent(PdfLanguage.NB, null).copy(agreementReference = null)
            )

        listOf(changeOfSupplierPdf, moveInPdf).forEach { pdf ->
            val text = pdfText(pdf)
            text shouldNotContain "Avtalereferanse:"
            text.replace(Regex("\\s+"), " ") shouldContain "har inngått strømavtale med strømleverandøren det vises til over"
        }
    }

    test("uses the same numeric move-in date format for organization PDFs in English") {
        val pdf = generator(useTestPdfNotice = false).generate(
            organizationMoveInContent(PdfLanguage.EN, LocalDate(2026, 5, 1))
        )

        pdfText(pdf) shouldContain "Move-in date: 01.05.2026"
    }

    test("uses the same numeric move-in date format for organization PDFs in Nynorsk") {
        val pdf = generator(useTestPdfNotice = false).generate(
            organizationMoveInContent(PdfLanguage.NN, LocalDate(2026, 5, 1))
        )

        pdfText(pdf) shouldContain "Innflyttingsdato: 01.05.2026"
    }

    test("generates a localized framework agreement PDF with an end date") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.EnergySupplierFrameworkAgreement(
                language = PdfLanguage.EN,
                organizationName = "Navn AS",
                organizationNumber = "100 010 001",
                balanceSupplierName = "Elvekraft",
                agreementReference = "Elvekraft Framework Agreement ABC213",
                startDate = LocalDate(2027, 1, 1),
                endDate = LocalDate(2029, 12, 31),
            )
        )

        val text = pdfText(pdf)
        text shouldContain "Framework Agreement Confirmation"
        text shouldContain "Navn AS"
        text shouldContain "100 010 001"
        text shouldContain "Elvekraft Framework Agreement ABC213"
        text shouldContain "Agreement reference: Elvekraft Framework Agreement ABC213"
        text shouldContain "Energy supplier: "
        text shouldContain "01 January 2027"
        text shouldContain "31 December 2029"
        pdfLanguage(pdf) shouldBe "en-US"
    }

    test("renders ongoing framework agreement when the end date is absent") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.EnergySupplierFrameworkAgreement(
                language = PdfLanguage.NB,
                organizationName = "Navn AS",
                organizationNumber = "100 010 001",
                balanceSupplierName = "Elvekraft",
                agreementReference = "Elvekraft Rammeavtale ABC213",
                startDate = LocalDate(2027, 1, 1),
                endDate = null,
            )
        )

        val text = pdfText(pdf)
        text shouldContain "01. januar 2027"
        text shouldContain "Gyldig til: Til den avsluttes"
        pdfLanguage(pdf) shouldBe "nb-NO"
    }

    test("shows signing as start and termination as end when framework agreement dates are absent") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.EnergySupplierFrameworkAgreement(
                language = PdfLanguage.NB,
                organizationName = "Navn AS",
                organizationNumber = "100 010 001",
                balanceSupplierName = "Elvekraft",
                agreementReference = "Elvekraft Rammeavtale ABC213",
                startDate = null,
                endDate = null,
            )
        )

        val text = pdfText(pdf)
        text shouldContain "Gyldig fra: Ved signering"
        text shouldContain "Gyldig til: Til den avsluttes"
    }

    test("formats framework agreement dates using the Nynorsk locale") {
        val pdf = generator(useTestPdfNotice = false).generate(
            AuthorizationDocumentPdfContent.EnergySupplierFrameworkAgreement(
                language = PdfLanguage.NN,
                organizationName = "Navn AS",
                organizationNumber = "100 010 001",
                balanceSupplierName = "Elvekraft",
                agreementReference = "Elvekraft Rammeavtale ABC213",
                startDate = LocalDate(2027, 1, 1),
                endDate = LocalDate(2029, 12, 31),
            )
        )

        val text = pdfText(pdf)
        text shouldContain "01. januar 2027"
        text shouldContain "31. desember 2029"
        pdfLanguage(pdf) shouldBe "nn-NO"
    }

    test("adds test watermark and metadata when configured") {
        val pdf = generator(useTestPdfNotice = true).generate(changeOfSupplierContent())

        pdfText(pdf) shouldContain "TESTDOKUMENT"
        pdfCustomMetadata(pdf, "testDocument") shouldBe "true"
    }

    test("does not add test watermark or metadata when disabled") {
        val pdf = generator(useTestPdfNotice = false).generate(changeOfSupplierContent())

        pdfText(pdf) shouldNotContain "TESTDOKUMENT"
        pdfCustomMetadata(pdf, "testDocument").shouldBeNull()
    }
})

private fun generator(useTestPdfNotice: Boolean) = MustachePdfGenerator(
    PdfGeneratorConfig(
        mustacheResourcePath = "templates",
        useTestPdfNotice = useTestPdfNotice,
    )
)

private fun changeOfSupplierContent() = AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForPerson(
    language = PdfLanguage.NB,
    customerName = "Requester",
    meteringPoints = listOf(
        MeteringPointPdfContent(
            address = "Address 1",
            id = "Meter123",
            meterNumber = "123456789",
        ),
    ),
    balanceSupplierName = "Balance Supplier",
    balanceSupplierContractName = "Contract Name",
)

private fun personMoveInContent(language: PdfLanguage) =
    AuthorizationDocumentPdfContent.MoveInAndChangeOfBalanceSupplierForPerson(
        language = language,
        customerName = "Customer",
        meteringPoints = listOf(
            MeteringPointPdfContent(
                address = "Address 1",
                id = "Meter123",
                meterNumber = "123456789",
            ),
        ),
        balanceSupplierName = "Balance Supplier",
        balanceSupplierContractName = "Contract Name",
        moveInDate = LocalDate(2026, 5, 1),
    )

private fun organizationChangeOfSupplierContent(
    language: PdfLanguage = PdfLanguage.NB,
) = AuthorizationDocumentPdfContent.ChangeOfBalanceSupplierForOrganisation(
    language = language,
    organizationName = "Navn AS",
    organizationNumber = "100 010 001",
    meteringPoints = listOf(
        MeteringPointPdfContent(
            address = "Bjørkeveien 18C, 0168 Oslo",
            id = "707057500047917289",
            meterNumber = "57390234",
        ),
    ),
    balanceSupplierName = "Norgesstrøm",
    agreementReference = "ABC123",
)

private fun organizationMoveInContent(
    language: PdfLanguage,
    moveInDate: LocalDate?,
) = AuthorizationDocumentPdfContent.MoveInAndChangeOfBalanceSupplierForOrganisation(
    language = language,
    organizationName = "Navn AS",
    organizationNumber = "100 010 001",
    meteringPoints = listOf(
        MeteringPointPdfContent(
            address = "Bjørkeveien 18C, 0168 Oslo",
            id = "707057500047917289",
            meterNumber = "57390234",
        ),
    ),
    balanceSupplierName = "Norgesstrøm",
    agreementReference = "ABC123",
    moveInDate = moveInDate,
)

private fun pdfText(pdf: ByteArray): String =
    Loader.loadPDF(pdf).use { PDFTextStripper().getText(it) }

private fun pdfFontNamesFor(pdf: ByteArray, searchText: String): List<String> =
    Loader.loadPDF(pdf).use { document ->
        val fontNames = mutableListOf<String>()
        val stripper = object : PDFTextStripper() {
            override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                if (text.contains(searchText)) {
                    fontNames += textPositions.map { it.font.name }
                }
                super.writeString(text, textPositions)
            }
        }
        stripper.getText(document)
        fontNames
    }

private fun pdfLanguage(pdf: ByteArray): String? =
    Loader.loadPDF(pdf).use { it.documentCatalog.language }

private fun pdfAuthor(pdf: ByteArray): String? =
    Loader.loadPDF(pdf).use { it.documentInformation.author }

private fun pdfCustomMetadata(pdf: ByteArray, key: String): String? =
    Loader.loadPDF(pdf).use { it.documentInformation.getCustomMetadataValue(key) }
