package com.example

import com.example.domain.importer.ExternalSqliteStructuredFieldParser
import com.example.domain.importer.ExternalSqliteExplorerRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExternalSqliteStructuredFieldParserTests {

    @Test
    fun parsesPhoneMoreDataJsonFragmentWithoutLeadingBrace() {
        val parsed = ExternalSqliteStructuredFieldParser.parsePhoneMoreData(
            "\"phone_model\":\"Galaxy\",\"phone_brand\":\"Samsung\",\"subscriberID\":\"310260\""
        )

        assertNotNull(parsed)
        val deviceFields = parsed!!.fields.toMap()
        assertEquals("Galaxy", deviceFields["phone_model"])
        assertEquals("Samsung", deviceFields["phone_brand"])
        assertEquals("310260", deviceFields["subscriberID"])
        assertEquals("موديل الهاتف", ExternalSqliteStructuredFieldParser.labelForKey("phone_model"))
    }

    @Test
    fun parsesEveryPhoneAccountObjectWithoutAssumingOneAccountKey() {
        val parsed = ExternalSqliteStructuredFieldParser.parsePhoneAccounts(
            """[{"type":"Google","account":"first@example.test"},{"type":"Telegram","username":"second_user","account":"@second"}]"""
        )

        assertEquals(2, parsed.size)
        val firstAccount = parsed[0].fields.toMap()
        val secondAccount = parsed[1].fields.toMap()
        assertEquals("Google", firstAccount["type"])
        assertEquals("first@example.test", firstAccount["account"])
        assertEquals("second_user", secondAccount["username"])
        assertEquals("@second", secondAccount["account"])
    }

    @Test
    fun reportsSearchColumnsThatCannotUseNativeIndexes() {
        val schema = ExternalSqliteExplorerRepository.Schema(
            tables = listOf(
                ExternalSqliteExplorerRepository.TableInfo(
                    name = "companys_numbers",
                    estimatedRows = null,
                    rowIdColumn = "rowid",
                    columns = listOf(
                        ExternalSqliteExplorerRepository.ColumnInfo("number", "INTEGER", true, 1),
                        ExternalSqliteExplorerRepository.ColumnInfo("imei_number", "TEXT", false, 0),
                        ExternalSqliteExplorerRepository.ColumnInfo("card_number", "TEXT", false, 0)
                    ),
                    indexedColumns = setOf("number")
                )
            ),
            relationships = emptyList()
        )

        val missing = ExternalSqliteExplorerRepository.unindexedSearchColumns(
            schema,
            setOf(
                ExternalSqliteExplorerRepository.SearchMode.COMPREHENSIVE_PHONE,
                ExternalSqliteExplorerRepository.SearchMode.IMEI_SERIAL,
                ExternalSqliteExplorerRepository.SearchMode.CARD_NUMBER
            )
        )

        assertTrue(missing.contains("companys_numbers.imei_number"))
        assertTrue(missing.contains("companys_numbers.card_number"))
        assertFalse(missing.contains("companys_numbers.number"))
    }

    @Test
    fun malformedStructuredValuesRemainVisibleAsRawText() {
        val accounts = ExternalSqliteStructuredFieldParser.parsePhoneAccounts("[invalid-json")
        val device = ExternalSqliteStructuredFieldParser.parsePhoneMoreData("\"phone_model\":")
        assertEquals("[invalid-json", accounts.single().rawFallback)
        assertEquals("\"phone_model\":", device?.rawFallback)
        assertFalse(accounts.single().fields.isNotEmpty())
    }
}
