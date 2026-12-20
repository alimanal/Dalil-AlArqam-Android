package com.example

import com.example.domain.importer.OwnerFolderNameResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnerFolderNameResolverTests {
    @Test fun nearestPersonalFolderWinsOverGenericAndDateFolders() {
        assertEquals(
            "محمد صالح",
            OwnerFolderNameResolver.resolve(
                listOf("Downloads", "تفريغات", "2026", "محمد صالح"),
                "numbers.xlsx"
            )
        )
    }

    @Test fun genericStorageFoldersFallBackToCleanFileName() {
        assertEquals(
            "أحمد علي",
            OwnerFolderNameResolver.resolve(
                listOf("Documents", "Backups", "2026-12"),
                "أحمد_علي.xlsx"
            )
        )
    }
}
