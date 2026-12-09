package com.example

import com.example.domain.importer.ColumnDetector
import com.example.domain.importer.SpreadsheetTemplateIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColumnDetectorPreambleTests {
    @Test
    fun skipsTitleAndReportRowsBeforeTheActualHeader() {
        val detected = ColumnDetector.detectColumns(listOf(
            listOf("كشف بيانات جهات الاتصال"),
            listOf("اسم الملف", "تاريخ التفريغ"),
            listOf("الاسم الكامل", "رقم الهاتف", "رقم إضافي"),
            listOf("محمد حسن حسين", "712345678", "711234567"),
            listOf("علي صالح", "770123456", "")
        ))
        assertTrue(detected.hasHeaderRow)
        assertEquals(2, detected.headerRowIndex)
        assertEquals("الاسم الكامل", detected.headers[0])
        assertEquals(2, detected.dataRows.size)
        assertEquals(4, detected.firstDataRowNumber)
        assertEquals(0, detected.detectedNameColumn)
        assertEquals(listOf(1, 2), detected.detectedPhoneColumns)
    }

    @Test
    fun keepsFirstDataRecordWhenThereIsNoHeader() {
        val detected = ColumnDetector.detectColumns(listOf(
            listOf("محمد حسن", "712345678"),
            listOf("علي صالح", "770123456")
        ))
        assertTrue(!detected.hasHeaderRow)
        assertEquals(2, detected.dataRows.size)
        assertEquals(1, detected.firstDataRowNumber)
    }

    @Test
    fun detectsGenericPhoneColumnFromValidNumberEmbeddedInText() {
        val detected = ColumnDetector.detectColumns(listOf(
            listOf("Field A", "Field B"),
            listOf("محمد حسن", "هاتف: 712345678"),
            listOf("علي صالح", "رقم الجوال 770123456")
        ))
        assertTrue(detected.hasHeaderRow)
        assertEquals(0, detected.detectedNameColumn)
        assertEquals(listOf(1), detected.detectedPhoneColumns)
        assertEquals(2, detected.dataRows.size)
    }

    @Test
    fun templateKeyOnlyGroupsTablesWithHeaders() {
        assertEquals(
            SpreadsheetTemplateIdentity.key(listOf("الاسم", "رقم الهاتف"), true),
            SpreadsheetTemplateIdentity.key(listOf(" الاسم ", "رقم الهاتف"), true)
        )
        assertEquals(null, SpreadsheetTemplateIdentity.key(listOf("عمود 1", "عمود 2"), false))
    }
}