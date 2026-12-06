package com.example

import com.example.domain.importer.ExcelRowPhoneDeduplicator
import com.example.domain.importer.ColumnDetector
import com.example.domain.importer.ImportWorker
import com.example.domain.importer.ImportSourceType
import com.example.domain.importer.ParsedSheetTable
import com.example.domain.importer.SpreadsheetImporter
import com.example.domain.normalization.ArabicNormalizer
import com.example.domain.normalization.PhoneNormalizer
import com.example.domain.normalization.YemenOperator
import com.example.domain.normalization.YemenOperatorDetector
import com.example.domain.normalization.YemenLineType
import com.example.domain.normalization.YemenPrefixEvidence
import com.example.domain.normalization.PhoneValidationStatus
import jxl.Workbook
import jxl.write.Label
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DaleelEngineUnitTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `arabic normalizer handles alef hamza diacritics tatweel and condensed spacing`() {
        val (norm1, cond1) = ArabicNormalizer.normalizeAndCondense("أَحْمَـــدْ إِبْرَاهِيم")
        val (norm2, cond2) = ArabicNormalizer.normalizeAndCondense("احمد   ابراهيم")
        assertEquals(norm2, norm1)
        assertEquals(cond2, cond1)

        val (_, abd1) = ArabicNormalizer.normalizeAndCondense("عبد الرحمن")
        val (_, abd2) = ArabicNormalizer.normalizeAndCondense("عبدالرحمن")
        assertEquals(abd1, abd2)

        val (hamza1, _) = ArabicNormalizer.normalizeAndCondense("فؤاد رئيس")
        val (hamza2, _) = ArabicNormalizer.normalizeAndCondense("فواد رييس")
        assertEquals(hamza2, hamza1)
    }

    @Test
    fun `Yemeni operator detector identifies allocated prefixes and fixed wireless 101`() {
        assertEquals(YemenOperator.Y_TELECOM, YemenOperatorDetector.detect("٠٧٠١٢٣٤٥٦٧").operator)
        assertEquals(YemenOperator.SABAFON, YemenOperatorDetector.detect("0711234567").operator)
        val sabafon72 = YemenOperatorDetector.detect("+967721234567")
        assertEquals(YemenOperator.SABAFON, sabafon72.operator)
        assertEquals(YemenPrefixEvidence.ITU_NNP_2026, sabafon72.evidence)
        assertEquals(YemenOperator.YOU, YemenOperatorDetector.detect("0731234567").operator)
        assertEquals(YemenOperator.YEMEN_MOBILE, YemenOperatorDetector.detect("0771234567").operator)
        val yemenMobile78 = YemenOperatorDetector.detect("0781234567")
        assertEquals(YemenOperator.YEMEN_MOBILE, yemenMobile78.operator)
        assertEquals(YemenPrefixEvidence.OPERATOR_ANNOUNCEMENT, yemenMobile78.evidence)
        val fixedWirelessLocal = YemenOperatorDetector.detect("0101234567")
        assertEquals(YemenOperator.TELEYEMEN_4G, fixedWirelessLocal.operator)
        assertEquals(
            YemenOperator.TELEYEMEN_4G,
            YemenOperatorDetector.detect("101182283").operator
        )
        val fixedWireless = YemenOperatorDetector.detect("101234567")
        assertEquals(YemenPrefixEvidence.LOCAL_REPORT, fixedWireless.evidence)
        assertEquals(YemenOperator.TELEYEMEN_4G, fixedWireless.operator)
        assertEquals(YemenLineType.FIXED_WIRELESS_4G, fixedWireless.lineType)
        val thurayaInternational = YemenOperatorDetector.detect("+882 16 1234 5678")
        assertEquals(YemenOperator.THURAYA, thurayaInternational.operator)
        assertEquals(YemenLineType.SATELLITE, thurayaInternational.lineType)
        assertEquals(YemenPrefixEvidence.ITU_E164_SHARED_CODE, thurayaInternational.evidence)

        val thurayaInternational00 = YemenOperatorDetector.detect("008821612345678")
        assertEquals(YemenOperator.THURAYA, thurayaInternational00.operator)

        val thurayaArabicDigits = YemenOperatorDetector.detect("٠٠٨٨٢١٦١٢٣٤٥٦٧٨")
        assertEquals(YemenOperator.THURAYA, thurayaArabicDigits.operator)

        assertEquals(YemenOperator.PUBLIC_TELECOM_FIXED, YemenOperatorDetector.detect("01234567").operator)
    }

    @Test
    fun `arabic fuzzy token primitives rank likely typos and reject short tokens`() {
        val query = ArabicNormalizer.normalize("أحمد")
        val typo = ArabicNormalizer.normalize("أحمذ")
        val unrelated = ArabicNormalizer.normalize("خالد")

        assertTrue(ArabicNormalizer.characterTrigrams(query).isNotEmpty())
        assertTrue(ArabicNormalizer.trigramSimilarity(query, typo) >
            ArabicNormalizer.trigramSimilarity(query, unrelated))
        assertTrue(ArabicNormalizer.levenshteinSimilarity(query, typo) > 0.7)
        assertTrue(ArabicNormalizer.characterTrigrams("علي").isNotEmpty())
        assertTrue(ArabicNormalizer.characterTrigrams("من").isEmpty())
        assertEquals(0.0, ArabicNormalizer.trigramSimilarity("من", "من"), 0.0)
    }

    @Test
    fun `phone normalizer handles yemen international and invalid numbers without guessing`() {
        val yeLocal = PhoneNormalizer.normalize("777123456", "YE")
        assertTrue(yeLocal.isValid)
        assertTrue(yeLocal.isYemeni)
        assertEquals("+967777123456", yeLocal.normalizedPhone)
        assertEquals("777123456", yeLocal.rawPhone)

        val yeLeadingZero = PhoneNormalizer.normalize("0777123456", "YE")
        assertTrue(yeLeadingZero.isValid)
        assertEquals("+967777123456", yeLeadingZero.normalizedPhone)

        val yeIntl = PhoneNormalizer.normalize("00967 777 123 456", "YE")
        assertTrue(yeIntl.isValid)
        assertEquals("+967777123456", yeIntl.normalizedPhone)

        val yeNew72 = PhoneNormalizer.normalize("0721234567", "YE")
        assertTrue(yeNew72.isValid)
        assertTrue(yeNew72.isYemeni)
        assertEquals("+967721234567", yeNew72.normalizedPhone)

        val fixedSanaa = PhoneNormalizer.normalize("01234567", "YE")
        assertTrue(fixedSanaa.isValid)
        assertTrue(fixedSanaa.isYemeni)
        assertEquals("+9671234567", fixedSanaa.normalizedPhone)

        val fixedArea7 = PhoneNormalizer.normalize("07234567", "YE")
        assertTrue(fixedArea7.isValid)
        assertTrue(fixedArea7.isYemeni)
        assertEquals("+9677234567", fixedArea7.normalizedPhone)

        val ye72IntlAccess = PhoneNormalizer.normalize("00967 721 234 567", "YE")
        assertTrue(ye72IntlAccess.isValid)
        assertEquals("+967721234567", ye72IntlAccess.normalizedPhone)

        val fixedSanaaExtended = PhoneNormalizer.normalize("017512345", "YE")
        assertTrue(fixedSanaaExtended.isValid)
        assertEquals("+96717512345", fixedSanaaExtended.normalizedPhone)

        val fixedSanaaExtendedIntl = PhoneNormalizer.normalize("+96717512345", "YE")
        assertTrue(fixedSanaaExtendedIntl.isValid)
        assertEquals("+96717512345", fixedSanaaExtendedIntl.normalizedPhone)

        val yemenMobile78 = PhoneNormalizer.normalize("0781234567", "YE")
        assertTrue(yemenMobile78.isValid)
        assertTrue(yemenMobile78.isYemeni)
        assertEquals("+967781234567", yemenMobile78.normalizedPhone)

        val yemen4g101Local = PhoneNormalizer.normalize("0101234567", "YE")
        assertTrue(yemen4g101Local.isValid)
        assertEquals("+967101234567", yemen4g101Local.normalizedPhone)

        val yemen4g101 = PhoneNormalizer.normalize("101234567", "YE")
        assertTrue(yemen4g101.isValid)
        assertTrue(yemen4g101.isYemeni)
        assertEquals("+967101234567", yemen4g101.normalizedPhone)

        val yemen4g101International = PhoneNormalizer.normalize("+967101234567", "YE")
        assertTrue(yemen4g101International.isValid)
        assertEquals("+967101234567", yemen4g101International.normalizedPhone)

        val saIntl = PhoneNormalizer.normalize("+966501234567", "YE")
        assertTrue(saIntl.isValid)
        assertTrue(saIntl.isInternational)
        assertFalse(saIntl.isYemeni)
        assertEquals("SA", saIntl.countryCode)

        val tooShort = PhoneNormalizer.normalize("1234", "YE")
        assertFalse(tooShort.isValid)
        assertEquals(PhoneValidationStatus.TOO_SHORT, tooShort.validationStatus)

        val dummyRepeated = PhoneNormalizer.normalize("000000000", "YE")
        assertFalse(dummyRepeated.isValid)

        val empty = PhoneNormalizer.normalize("", "YE")
        assertFalse(empty.hasPhone)
        assertEquals(PhoneValidationStatus.MISSING, empty.validationStatus)
    }

    @Test
    fun `phone normalizer preserves spreadsheet formatting while exposing clean lookup digits`() {
        val formattedArabic = PhoneNormalizer.normalize("٠٧٧-٧١٢ (٣٤٥٦)", "YE")
        assertTrue(formattedArabic.isValid)
        assertEquals("+967777123456", formattedArabic.normalizedPhone)
        assertEquals("٠٧٧-٧١٢ (٣٤٥٦)", formattedArabic.rawPhone)
        assertEquals("0777123456", PhoneNormalizer.cleanForDisplay(formattedArabic.rawPhone))

        val formattedInternational = PhoneNormalizer.normalize(" +967 (777) 123-456 ", "YE")
        assertTrue(formattedInternational.isValid)
        assertEquals("+967777123456", formattedInternational.normalizedPhone)
        assertEquals("+967 (777) 123-456", formattedInternational.rawPhone)
        assertEquals("+967777123456", PhoneNormalizer.cleanForDisplay(formattedInternational.rawPhone))
    }

    @Test
    fun `external sqlite lookup keys cover common yemeni number notations`() {
        val normalized = PhoneNormalizer.normalize("٠٧٧-٧١٢ (٣٤٥٦)", "YE")
        val keys = PhoneNormalizer.externalLookupKeys("٠٧٧-٧١٢ (٣٤٥٦)", normalized)

        assertTrue(keys.contains("777123456"))
        assertTrue(keys.contains("+967777123456"))
        assertTrue(keys.contains("967777123456"))
        assertTrue(keys.contains("00967777123456"))
        assertTrue(keys.contains("0777123456"))
        assertTrue(keys.contains("٠٧٧٧١٢٣٤٥٦"))
        assertTrue(keys.contains("۰۷۷۷۱۲۳۴۵۶"))
    }

    @Test
    fun `spreadsheet logical content identity ignores filename but detects changed cells`() {
        val original = listOf(
            ParsedSheetTable(
                name = "Contacts",
                headers = listOf("الاسم", "الهاتف"),
                rows = listOf(listOf("محمد علي", "777123456")),
                hasHeaderRow = true,
                detectedNameColumn = 0,
                detectedPhoneColumns = listOf(1)
            )
        )
        val sameContentWithAnotherName = original.map { it.copy() }
        val differentContent = original.map { sheet ->
            sheet.copy(rows = listOf(listOf("محمد علي", "733123456")))
        }
        assertEquals(
            SpreadsheetImporter.computeContentHash(original),
            SpreadsheetImporter.computeContentHash(sameContentWithAnotherName)
        )
        assertTrue(
            SpreadsheetImporter.computeContentHash(original) !=
                SpreadsheetImporter.computeContentHash(differentContent)
        )
    }

    @Test
    fun `csv importer parses arabic windows-1256 and multiple phone columns`() {
        val csvFile = tempFolder.newFile("contacts.csv")
        val csvContent = "الاسم,الجوال 1,الجوال 2,العنوان\nمحمد أحمد,777123456,733111222,صنعاء\nسارة علي,,,عدن\n"
        csvFile.writeText(csvContent, Charsets.UTF_8)

        val sheets = SpreadsheetImporter.parseCsv(csvFile)
        assertEquals(1, sheets.size)
        val sheet = sheets.first()
        assertEquals(0, sheet.detectedNameColumn)
        assertEquals(listOf(1, 2), sheet.detectedPhoneColumns)
        assertEquals(2, sheet.rows.size)
    }

    @Test
    fun `xls binary importer parses multi sheet workbook with arabic and multiple phone columns`() {
        val xlsFile = tempFolder.newFile("legacy.xls")
        val wb = Workbook.createWorkbook(xlsFile)
        val s1 = wb.createSheet("الموظفين", 0)
        s1.addCell(Label(0, 0, "الاسم"))
        s1.addCell(Label(1, 0, "الهاتف"))
        s1.addCell(Label(2, 0, "موبايل 2"))
        s1.addCell(Label(0, 1, "أبو أحمد"))
        s1.addCell(Label(1, 1, "777123456"))
        s1.addCell(Label(2, 1, "711222333"))

        val s2 = wb.createSheet("الشركات", 1)
        s2.addCell(Label(0, 0, "الجهة"))
        s2.addCell(Label(1, 0, "الرقم"))
        s2.addCell(Label(0, 1, "شركة النور"))
        s2.addCell(Label(1, 1, "+967733444555"))
        wb.write()
        wb.close()

        val parsed = SpreadsheetImporter.parseXlsWithFallback(xlsFile)
        assertEquals(2, parsed.size)
        assertEquals("الموظفين", parsed[0].name)
        assertEquals("الشركات", parsed[1].name)
        assertEquals(listOf(1, 2), parsed[0].detectedPhoneColumns)
    }

    @Test
    fun `xlsx streaming importer parses multi sheet archive with sharedStrings`() {
        val xlsxFile = tempFolder.newFile("modern.xlsx")
        createMinimalMultiSheetXlsx(xlsxFile)

        val parsed = SpreadsheetImporter.parseXlsx(xlsxFile)
        assertEquals(2, parsed.size)
        assertEquals("العملاء", parsed[0].name)
        assertEquals("الدعم", parsed[1].name)
        assertNotNull(parsed[0].detectedNameColumn)
        assertTrue(parsed[0].detectedPhoneColumns.isNotEmpty())
        assertEquals("محمد علي", parsed[0].rows[0][0])
        assertEquals("777123456", parsed[0].rows[0][1])
    }

    @Test
    fun `vcf importer extracts multiple phones per vcard`() {
        val vcfFile = tempFolder.newFile("contacts.vcf")
        vcfFile.writeText(
            """
            BEGIN:VCARD
            VERSION:3.0
            FN:خالد المنصور
            TEL;TYPE=CELL:777123456
            TEL;TYPE=WORK:711999888
            END:VCARD
            """.trimIndent(),
            Charsets.UTF_8
        )
        val parsed = SpreadsheetImporter.parseVcf(vcfFile)
        assertEquals(1, parsed.size)
        assertEquals("خالد المنصور", parsed[0].rows[0][0])
        assertEquals("777123456", parsed[0].rows[0][1])
        assertEquals("711999888", parsed[0].rows[0][2])
    }

    @Test
    fun `column detector falls back cleanly to content heuristics when headers missing`() {
        val rows = listOf(
            listOf("صنعاء", "علي محمد", "777555444"),
            listOf("عدن", "نادية سعيد", "733222111")
        )
        val res = ColumnDetector.detectColumns(rows)
        assertFalse(res.hasHeaderRow)
        assertEquals(listOf(2), res.detectedPhoneColumns)
        assertNotNull(res.detectedNameColumn)
    }

    private fun createMinimalMultiSheetXlsx(dest: File) {
        ZipOutputStream(FileOutputStream(dest)).use { zip ->
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                          xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets>
                    <sheet name="العملاء" sheetId="1" r:id="rId1"/>
                    <sheet name="الدعم" sheetId="2" r:id="rId2"/>
                  </sheets>
                </workbook>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/_rels/workbook.xml.rels"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Target="worksheets/sheet2.xml"/>
                </Relationships>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="4" uniqueCount="4">
                  <si><t>الاسم</t></si>
                  <si><t>الجوال</t></si>
                  <si><t>محمد علي</t></si>
                  <si><t>فريق الدعم</t></si>
                </sst>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>777123456</v></c></row>
                  </sheetData>
                </worksheet>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("xl/worksheets/sheet2.xml"))
            zip.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                    <row r="2"><c r="A2" t="s"><v>3</v></c><c r="B2"><v>711000999</v></c></row>
                  </sheetData>
                </worksheet>
                """.trimIndent().toByteArray()
            )
            zip.closeEntry()
        }
    }
    @Test
    fun `spreadsheet batch manifest round trips ordered source metadata`() {
        val sources = listOf(
            ImportWorker.SerializableSpreadsheetSource(
                order = 2,
                fileName = "دفعة.csv",
                sourceType = ImportSourceType.CSV.name,
                filePath = "/app/files/spreadsheet-task/2.csv"
            ),
            ImportWorker.SerializableSpreadsheetSource(
                order = 1,
                fileName = "جهات.vcf",
                sourceType = ImportSourceType.VCF.name,
                filePath = "/app/files/spreadsheet-task/1.vcf"
            )
        )

        val encoded = ImportWorker.encodeSpreadsheetBatchManifest(sources)
        val decoded = ImportWorker.decodeSpreadsheetBatchManifest(encoded)

        assertEquals(sources, decoded.files)
        assertEquals(listOf(1, 2), decoded.files.sortedBy { it.order }.map { it.order })
    }

    @Test
    fun `direct SQLite import keeps unknown row count instead of requiring a pre-count`() {
        assertEquals(0L, ImportWorker.resolveExpectedTotalRows(-1L))
        assertEquals(0L, ImportWorker.resolveExpectedTotalRows(0L))
        assertEquals(123L, ImportWorker.resolveExpectedTotalRows(123L))
    }

    @Test
    fun `excel row removes only repeated valid Yemeni numbers and preserves original cells`() {
        val raw = listOf(
            " 0777123456 ",
            "00967 777 123 456",
            "711222333",
            "+966501234567",
            "1234"
        )
        val kept = ExcelRowPhoneDeduplicator.keepDistinctValidYemeniNumbers(raw)
        assertEquals(
            listOf(" 0777123456 ", "711222333", "+966501234567", "1234"),
            kept
        )
    }

}
