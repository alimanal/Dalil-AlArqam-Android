package com.example

import com.example.domain.importer.SqliteSourceFileStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteSourceFileStoreTests {

    @Test
    fun deleteRemovesDatabaseAndAllSqliteJournalFiles() {
        val root = createTempDirectory("sqlite-source-delete-").toFile()
        try {
            val sourceDirectory = File(root, "sqlite-sources").apply { mkdirs() }
            val database = File(sourceDirectory, "source.db")
            val wal = File(sourceDirectory, "source.db-wal")
            val shm = File(sourceDirectory, "source.db-shm")
            val journal = File(sourceDirectory, "source.db-journal")
            listOf(database, wal, shm, journal).forEach { file ->
                assertTrue(file.createNewFile())
                file.writeBytes(ByteArray(32) { 1 })
            }

            val store = SqliteSourceFileStore(
                RuntimeEnvironment.getApplication().contentResolver,
                root
            )

            assertTrue(store.delete(database))
            assertFalse(database.exists())
            assertFalse(wal.exists())
            assertFalse(shm.exists())
            assertFalse(journal.exists())
            assertTrue(store.delete(database))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun deleteRejectsFilesOutsideManagedSourceDirectory() {
        val root = createTempDirectory("sqlite-source-boundary-").toFile()
        try {
            val outside = File(root, "unrelated.db").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val store = SqliteSourceFileStore(
                RuntimeEnvironment.getApplication<android.app.Application>().contentResolver,
                root
            )

            val rejected = runCatching { store.delete(outside) }.isFailure
            assertTrue(rejected)
            assertTrue(outside.exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
