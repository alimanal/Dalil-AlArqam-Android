package com.example

import com.example.domain.importer.ExternalSqliteStructuredFieldParser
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
    fun malformedStructuredValuesRemainVisibleAsRawText() {
        val accounts = ExternalSqliteStructuredFieldParser.parsePhoneAccounts("[invalid-json")
        val device = ExternalSqliteStructuredFieldParser.parsePhoneMoreData("\"phone_model\":")
        assertEquals("[invalid-json", accounts.single().rawFallback)
        assertEquals("\"phone_model\":", device?.rawFallback)
        assertFalse(accounts.single().fields.isNotEmpty())
    }
}
