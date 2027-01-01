package com.example

import android.net.Uri
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import com.example.domain.importer.SqliteSourceFileStore
import com.example.domain.importer.SqliteDbImporter
import com.example.domain.importer.NativeRarExtractor
import com.example.domain.importer.NativeZipExtractor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteSourceFileStoreTests {

    @Test
    fun zipEntryPathValidationRejectsTraversalAndAbsolutePaths() {
        assertTrue(SqliteSourceFileStore.isSafeZipEntryName("backup/contacts.db"))
        assertTrue(SqliteSourceFileStore.isSafeZipEntryName("contacts.db"))
        assertFalse(SqliteSourceFileStore.isSafeZipEntryName("../contacts.db"))
        assertFalse(SqliteSourceFileStore.isSafeZipEntryName("backup/../../contacts.db"))
        assertFalse(SqliteSourceFileStore.isSafeZipEntryName("/tmp/contacts.db"))
        assertFalse(SqliteSourceFileStore.isSafeZipEntryName("C:\\temp\\contacts.db"))
        assertFalse(SqliteSourceFileStore.isSafeZipEntryName(""))
    }

    @Test
    fun stageCopiesSqliteSourceByteForByteAndReportsVerifiedSizeAndHash() = runBlocking {
        val root = createTempDirectory("sqlite-source-stage-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            // A file URI supplies a fresh stream for magic inspection and the subsequent copy,
            // matching SAF provider behaviour instead of reusing a consumed InputStream test double.
            val sourceFile = File(root, "large-source.db")
            val sourceBytes = ByteArray(2 * 1024 * 1024 + 137) { index ->
                ((index * 31 + 17) and 0xff).toByte()
            }
            byteArrayOf(83, 81, 76, 105, 116, 101, 32, 102, 111, 114, 109, 97, 116, 32, 51, 0).copyInto(sourceBytes)
            sourceFile.writeBytes(sourceBytes)
            val uri = Uri.fromFile(sourceFile)
            val store = SqliteSourceFileStore(app.contentResolver, root)
            val progress = mutableListOf<Long>()

            val staged = store.stage(uri, expectedSizeBytes = sourceBytes.size.toLong()) {
                progress += it
            }

            val stagedBytes = staged.file.readBytes()
            val expectedHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(sourceBytes)
                .joinToString("") { "%02x".format(it) }
            assertTrue(stagedBytes.contentEquals(sourceBytes))
            assertEquals(sourceBytes.size.toLong(), staged.sizeBytes)
            assertEquals(sourceBytes.size.toLong(), staged.file.length())
            assertEquals(expectedHash, staged.sha256)
            assertEquals(sourceBytes.size.toLong(), progress.last())
            assertTrue(progress.zipWithNext().all { (before, after) -> after > before })
            assertTrue(File(staged.file.parentFile, staged.file.name + ".part").exists().not())
            assertEquals(1, store.listStagedSources().size)
            assertTrue(store.delete(staged.file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageUsesOneAllocatableSpaceCheckForSmallMultiChunkDatabaseCopy() = runBlocking {
        val root = createTempDirectory("sqlite-source-space-checks-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val sourceFile = File(root, "multi-chunk.db")
            val sourceBytes = ByteArray(3 * 1024 * 1024 + 17) { index ->
                ((index * 13 + 7) and 0xff).toByte()
            }
            "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(sourceBytes)
            sourceFile.writeBytes(sourceBytes)
            val uri = Uri.fromFile(sourceFile)
            val allocatableSpaceChecks = AtomicInteger()
            val store = SqliteSourceFileStore(
                app.contentResolver,
                root,
                app,
                availableBytes = { _, _ ->
                    allocatableSpaceChecks.incrementAndGet()
                    Long.MAX_VALUE
                }
            )

            val staged = store.stage(uri, expectedSizeBytes = sourceBytes.size.toLong())

            assertTrue(staged.file.readBytes().contentEquals(sourceBytes))
            assertEquals(
                "Files smaller than the 64 MiB re-check interval must call the expensive provider once, before copying.",
                1,
                allocatableSpaceChecks.get()
            )
            assertTrue(store.delete(staged.file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageZipExtractsSingleDatabaseWithoutWritingArchivePaths() = runBlocking {
        // Android native ZIP execution is covered by NativeRarExtractorInstrumentationTests.
        assumeTrue("Native ZIP JNI is unavailable in the host Robolectric runtime", NativeZipExtractor.isNativeAvailable())
        val root = createTempDirectory("sqlite-zip-stage-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val uri = Uri.parse("content://test.provider/contacts.zip")
            val databaseBytes = sqliteHeaderBytes()
            shadowOf(app.contentResolver).registerInputStream(
                uri,
                ByteArrayInputStream(zipBytes("nested/contacts.db" to databaseBytes, "notes.txt" to "ignore".toByteArray()))
            )
            val store = SqliteSourceFileStore(app.contentResolver, root)

            val staged = store.stageZip(uri)

            assertTrue(staged.file.exists())
            assertTrue(staged.file.parentFile == File(root, "sqlite-sources"))
            assertTrue(staged.file.readBytes().contentEquals(databaseBytes))
            assertEquals(databaseBytes.size.toLong(), staged.sizeBytes)
            assertEquals(64, staged.sha256.length)
            assertEquals(1, store.listStagedSources().size)
            assertTrue(store.delete(staged.file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageZipRejectsArchiveWithoutDatabaseAndCleansPartialFiles() = runBlocking {
        // Android native ZIP execution is covered by NativeRarExtractorInstrumentationTests.
        assumeTrue("Native ZIP JNI is unavailable in the host Robolectric runtime", NativeZipExtractor.isNativeAvailable())
        val root = createTempDirectory("sqlite-zip-empty-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val uri = Uri.parse("content://test.provider/no-db.zip")
            shadowOf(app.contentResolver).registerInputStream(
                uri,
                ByteArrayInputStream(zipBytes("readme.txt" to byteArrayOf(1, 2, 3)))
            )
            val store = SqliteSourceFileStore(app.contentResolver, root)

            assertTrue(runCatching { store.stageZip(uri) }.isFailure)
            assertTrue(store.listStagedSources().isEmpty())
            assertTrue(File(root, "sqlite-sources").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageZipRejectsMultipleDatabaseEntriesAndCleansPartialFiles() = runBlocking {
        // Android native ZIP execution is covered by NativeRarExtractorInstrumentationTests.
        assumeTrue("Native ZIP JNI is unavailable in the host Robolectric runtime", NativeZipExtractor.isNativeAvailable())
        val root = createTempDirectory("sqlite-zip-multiple-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val uri = Uri.parse("content://test.provider/multiple.zip")
            val bytes = sqliteHeaderBytes()
            shadowOf(app.contentResolver).registerInputStream(
                uri,
                ByteArrayInputStream(zipBytes("one.db" to bytes, "two.db" to bytes))
            )
            val store = SqliteSourceFileStore(app.contentResolver, root)

            assertTrue(runCatching { store.stageZip(uri) }.isFailure)
            assertTrue(store.listStagedSources().isEmpty())
            assertTrue(File(root, "sqlite-sources").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageZipRejectsTraversalEntryAndCleansPartialFiles() = runBlocking {
        // Android native ZIP execution is covered by NativeRarExtractorInstrumentationTests.
        assumeTrue("Native ZIP JNI is unavailable in the host Robolectric runtime", NativeZipExtractor.isNativeAvailable())
        val root = createTempDirectory("sqlite-zip-traversal-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val uri = Uri.parse("content://test.provider/traversal.zip")
            shadowOf(app.contentResolver).registerInputStream(
                uri,
                ByteArrayInputStream(zipBytes("../escape.db" to sqliteHeaderBytes()))
            )
            val store = SqliteSourceFileStore(app.contentResolver, root)

            assertTrue(runCatching { store.stageZip(uri) }.isFailure)
            assertTrue(store.listStagedSources().isEmpty())
            assertTrue(File(root, "sqlite-sources").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageDetectsRar4ByMagicBytesWithArbitraryExtensionAndVerifiesSha256() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val root = createTempDirectory("sqlite-rar4-stage-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val databaseFile = File(root, "source.db")
            SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES(?, ?)", arrayOf("RAR Contact", "777123456"))
            }
            val databaseBytes = databaseFile.readBytes()
            val archiveBytes = RarTestFixtures.rar4Stored("nested/contacts.sqlite3", databaseBytes)
            val archiveFile = File(root, "opaque-source.bin").apply { writeBytes(archiveBytes) }
            val uri = Uri.fromFile(archiveFile)
            val store = SqliteSourceFileStore(app.contentResolver, root)

            // stage() must use the RAR4 signature, not the misleading .bin extension.
            val staged = store.stage(uri)
            val expectedHash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(databaseBytes)
                .joinToString("") { "%02x".format(it) }

            assertTrue(staged.file.exists())
            assertTrue(staged.file.parentFile == File(root, "sqlite-sources"))
            assertTrue(staged.file.readBytes().contentEquals(databaseBytes))
            assertEquals(databaseBytes.size.toLong(), staged.sizeBytes)
            assertEquals(expectedHash, staged.sha256)
            assertEquals("contacts", SqliteDbImporter.inspectDatabase(staged.file).single { it.name == "contacts" }.name)
            assertEquals(1, store.listStagedSources().size)
            assertTrue(store.delete(staged.file))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageRejectsRarWithoutDatabaseAndCleansPartialFiles() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val root = createTempDirectory("sqlite-rar-empty-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val archive = RarTestFixtures.rar4Stored("readme.txt", "not a database".toByteArray())
            val uri = Uri.fromFile(File(root, "no-database.rar").apply { writeBytes(archive) })
            val store = SqliteSourceFileStore(app.contentResolver, root)

            val error = runCatching { store.stage(uri) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("لم يُعثر"))
            assertTrue(store.listStagedSources().isEmpty())
            assertTrue(File(root, "sqlite-sources").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageRejectsRarTraversalEntryWithoutCreatingOutsideFiles() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val root = createTempDirectory("sqlite-rar-traversal-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val archive = RarTestFixtures.rar4Stored("../escape.db", sqliteHeaderBytes())
            val uri = Uri.fromFile(File(root, "traversal.rar").apply { writeBytes(archive) })
            val store = SqliteSourceFileStore(app.contentResolver, root)

            val error = runCatching { store.stage(uri) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("مسار غير آمن"))
            assertFalse(File(root, "escape.db").exists())
            assertTrue(store.listStagedSources().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun stageRejectsPasswordProtectedRarWithArabicMessage() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val root = createTempDirectory("sqlite-rar-protected-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val archive = RarTestFixtures.rar4Stored(
                "protected.db",
                sqliteHeaderBytes(),
                passwordProtected = true
            )
            val uri = Uri.fromFile(File(root, "protected.rar").apply { writeBytes(archive) })
            val store = SqliteSourceFileStore(app.contentResolver, root)

            val error = runCatching { store.stage(uri) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("أرشيف RAR محمي بكلمة مرور"))
            assertTrue(store.listStagedSources().isEmpty())
            assertTrue(File(root, "sqlite-sources").listFiles().orEmpty().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun validRar5IsParsedInsteadOfBeingMisclassifiedAsUnsupported() = runBlocking {
        assumeTrue("Native archive extraction is verified in Android instrumentation tests.", NativeRarExtractor.isAvailable())
        val root = createTempDirectory("sqlite-rar5-supported-").toFile()
        try {
            val app = RuntimeEnvironment.getApplication()
            val encodedArchive = "UmFyIRoHAQDz4YLrCwEFBwAGAQGAgIAATS800SUCAwuHAASHACC6fRl6gAAA" +
                "CUZJTEUxLlRYVAoDAgDwWYPlessBZmlsZTENCqOo3u8lAgMLhwAEhwAg48Nf" +
                "eIAAAAlGSUxFMi5UWFQKAwIAd+2G5XrLAWZpbGUyDQodd1ZRAwUEAA=="
            val archive = Base64.decode(encodedArchive, Base64.DEFAULT)
            val uri = Uri.fromFile(File(root, "rar5-no-database.data").apply { writeBytes(archive) })
            val store = SqliteSourceFileStore(app.contentResolver, root)

            val error = runCatching { store.stage(uri) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("لم يُعثر داخل أرشيف RAR"))
            assertFalse(error?.message.orEmpty().contains("RAR5 غير مدعوم"))
            assertTrue(store.listStagedSources().isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }
    private fun sqliteHeaderBytes(): ByteArray =
        ByteArray(100).also { bytes ->
            "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(bytes)
        }

    private fun zipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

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
                RuntimeEnvironment.getApplication().contentResolver,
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
