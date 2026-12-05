package com.example

import com.example.domain.importer.SqliteRowIdCursorToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SqliteCompositeCursorTokenTests {

    @Test
    fun roundTripsTwoComponentOneToManyCursorIncludingNullChild() {
        val values = listOf<Long?>(-17L, null)
        assertEquals(values, SqliteRowIdCursorToken.decode(SqliteRowIdCursorToken.encode(values)))
    }

    @Test
    fun roundTripsThreeComponentManyToManyCursor() {
        val values = listOf<Long?>(Long.MIN_VALUE, 0L, Long.MAX_VALUE)
        assertEquals(values, SqliteRowIdCursorToken.decode(SqliteRowIdCursorToken.encode(values)))
    }

    @Test
    fun roundTripsFiveComponentManyToManyCursorWithNullExtendedJoins() {
        val values = listOf<Long?>(42L, 17L, null, null, null)
        assertEquals(values, SqliteRowIdCursorToken.decode(SqliteRowIdCursorToken.encode(values)))
    }

    @Test
    fun rejectsUnknownVersionsMalformedValuesAndWrongComponentCounts() {
        assertNull(SqliteRowIdCursorToken.decode("r2|2|V1|V2"))
        assertNull(SqliteRowIdCursorToken.decode("r1|2|V1"))
        assertNull(SqliteRowIdCursorToken.decode("r1|2|V1|Vnot-a-number"))
        assertNull(SqliteRowIdCursorToken.decode("r1|6|V1|V2|V3|V4|V5|V6"))
        assertNull(SqliteRowIdCursorToken.decode(null))
    }
}
