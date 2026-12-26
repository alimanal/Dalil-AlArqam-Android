package com.example.domain.importer

/** Compatibility facade; all content decisions are delegated to the sheet classifier. */
object ContactsOnlyFileFilter {
    fun isSmsLikeFile(fileName: String, sheets: List<ParsedSheetTable> = emptyList()): Boolean =
        SheetContentClassifier.isExcludedContactImportFileName(fileName) || sheets.any { sheet ->
            SheetContentClassifier.classify(sheet, fileName).type in
                setOf(SheetContentType.SMS, SheetContentType.CALL_LOG)
        }

    fun isContactsOnlyCandidate(fileName: String, sheets: List<ParsedSheetTable>): Boolean {
        if (!SheetContentClassifier.isSupportedExcelImportFileName(fileName)) return false
        if (SheetContentClassifier.isContactSpreadsheetFileName(fileName)) return false
        if (isSmsLikeFile(fileName, sheets)) return false
        if (SheetContentClassifier.isContactFileName(fileName)) return true
        return sheets.any { sheet ->
            SheetContentClassifier.classify(sheet, fileName).type == SheetContentType.CONTACTS
        } || (sheets.isEmpty() && fileName.substringAfterLast('.', "")
            .equals("vcf", ignoreCase = true))
    }
}
