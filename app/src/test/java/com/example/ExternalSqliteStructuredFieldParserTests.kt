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
        assertEquals(
            listOf(
                "phone_model" to "Galaxy",
                "phone_brand" to "Samsung",
                "subscriberID" to "310260"
            ),
            parsed!!.fields
        )
        assertEquals("موديل الهاتف", ExternalSqliteStructuredFieldParser.labelForKey("phone_model"))
    }

    @Test
    fun parsesEveryPhoneAccountObjectWithoutAssumingOneAccountKey() {
        val parsed = ExternalSqliteStructuredFieldParser.parsePhoneAccounts(
            """[{"type":"Google","account":"first@example.test"},{"type":"Telegram","username":"second_user","account":"@second"}]"""
        )

        assertEquals(2, parsed.size)
        assertEquals(
            listOf("type" to "Google", "account" to "first@example.test"),
            parsed[0].fields
        )
        assertTrue(parsed[1].fields.contains("username" to "second_user"))
        assertTrue(parsed[1].fields.contains("account" to "@second"))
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
