package com.example

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.importer.NativeRarExtractor
import com.example.domain.importer.NativeZipExtractor
import com.example.domain.importer.ExternalSqliteExplorerRepository
import com.example.domain.importer.SqliteSourceFileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import android.os.ParcelFileDescriptor
import java.security.MessageDigest
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class NativeRarExtractorInstrumentationTests {
    @Test
    fun threeStagePipelineAndPreallocationHandleLargeRar4Rar5Zip64AndDeflate64() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "three-stage-large-" + System.nanoTime()).apply { mkdirs() }
        val payload = ByteArray(34 * 1024 * 1024) { index ->
            ((index * 31 + 7) and 0xff).toByte()
        }
        val expectedHash = sha256(payload)
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)

        suspend fun verify(name: String, bytes: ByteArray) {
            val archive = File(root, name)
            archive.writeBytes(bytes)
            val progress = java.util.concurrent.CopyOnWriteArrayList<Long>()
            val staged = store.stage(Uri.fromFile(archive)) { progress.add(it) }
            try {
                assertEquals(payload.size.toLong(), staged.sizeBytes)
                assertEquals(expectedHash, staged.sha256)
                assertTrue(staged.file.readBytes().contentEquals(payload))
                val updates = progress.toList()
                assertTrue("Large extraction must emit progress.", updates.isNotEmpty())
                assertTrue("Progress must be strictly monotonic.", updates.zipWithNext().all { it.first < it.second })
                assertTrue("Progress callback must cross the 32 MiB batch threshold.", updates.any { it >= 32L * 1024L * 1024L })
            } finally {
                store.delete(staged.file)
                archive.delete()
            }
        }

        try {
            verify("large-rar4.rar", rar4Stored("nested/logsdb.db", payload))
            verify("large-rar5.rar", rar5Stored("nested/logsdb.db", payload))
            verify("large-zip64-stored.zip", zip64Stored("nested/logsdb.db", payload))
            val standardDeflate = ByteArrayOutputStream()
            ZipOutputStream(standardDeflate).use { zip ->
                zip.putNextEntry(ZipEntry("nested/logsdb.db"))
                zip.write(payload)
                zip.closeEntry()
            }
            verify("large-deflate.zip", standardDeflate.toByteArray())
            verify("large-zip64-deflate64.zip", zip64Deflate64("nested/logsdb.db", payload))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun nativeEngineRegistersRar4Rar5And64BitArchiveSizes() {
        val capabilities = NativeRarExtractor.formatCapabilities()
        assertTrue("RAR4 reader must be linked into the native engine.", capabilities and 1 != 0)
        assertTrue("RAR5 reader must be linked into the native engine.", capabilities and 2 != 0)
        assertEquals("UnRAR must be built with 64-bit file offsets on Android.", 64, NativeRarExtractor.archiveSizeWidthBits())
    }

    @Test
    fun extractsRar4SqliteDirectlyFromTheFileDescriptorWithStreamingHash() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "native-rar-" + System.nanoTime()).apply { mkdirs() }
        val databaseFile = File(root, "source.db")
        val archiveFile = File(root, "source.rar")
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        try {
            SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { db ->
                db.execSQL("CREATE TABLE contacts(name TEXT NOT NULL, phone TEXT NOT NULL)")
                db.execSQL("CREATE INDEX idx_contacts_phone ON contacts(phone)")
                db.execSQL("INSERT INTO contacts(name, phone) VALUES('Native RAR', '777123456')")
            }
            val databaseBytes = databaseFile.readBytes()
            archiveFile.writeBytes(rar4Stored("nested/contacts.db", databaseBytes))
            val staged = store.stageRar(Uri.fromFile(archiveFile))
            try {
                assertEquals(databaseBytes.size.toLong(), staged.sizeBytes)
                assertEquals(sha256(databaseBytes), staged.sha256)
                assertTrue(staged.file.readBytes().contentEquals(databaseBytes))
                SQLiteDatabase.openDatabase(
                    staged.file.absolutePath, null, SQLiteDatabase.OPEN_READONLY
                ).use { db ->
                    db.rawQuery("SELECT phone FROM contacts LIMIT 1", null).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals("777123456", cursor.getString(0))
                    }
                }
            } finally {
                store.delete(staged.file)
            }
        } finally {
            databaseFile.delete()
            archiveFile.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun extractsRar5StoredDatabaseEntryThroughTheNativeFileDescriptorPath() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "native-rar5-db-" + System.nanoTime()).apply { mkdirs() }
        val archiveFile = File(root, "rar5-sqlite-entry.rar")
        val encoded = "UmFyIRoHAQAzkrXlCgEFBgAFAQGAgAB2cxqXLAIDC50ABJ0ApIMCtEOglYAAAQ5o" +
            "ZWxsbzEyMzQ1Ni5kYgoDE34Oq1tW6Q4aaGVsbG8gbGliYXJjaGl2ZSB0ZXN0IHN1" +
            "aXRlIQodd1ZRAwUEAA=="
        val expected = "hello libarchive test suite!\n".toByteArray(Charsets.US_ASCII)
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        try {
            archiveFile.writeBytes(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT))
            val staged = store.stageRar(Uri.fromFile(archiveFile))
            try {
                assertEquals(expected.size.toLong(), staged.sizeBytes)
                assertEquals(sha256(expected), staged.sha256)
                assertTrue(staged.file.readBytes().contentEquals(expected))
                assertEquals(64, NativeRarExtractor.archiveSizeWidthBits())
            } finally {
                store.delete(staged.file)
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun extractsActuallyCompressedRar5EntryWithUnrarStreamingCallback() {
        // This upstream fixture is explicitly a compressed RAR5 stream, not RAR_STORE.
        // Its decoded test.bin payload is 300 little-endian uint32 values.
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "unrar-compressed-rar5-" + System.nanoTime()).apply { mkdirs() }
        val archiveFile = File(root, "test_read_format_rar5_compressed.rar")
        val outputFile = File(root, "test.bin")
        try {
            val uuencoded = instrumentation.context.assets.open(
                "test_read_format_rar5_compressed.rar.uu"
            ).bufferedReader().use { it.readText() }
            archiveFile.writeBytes(decodeUu(uuencoded))

            val expected = ByteArray(300 * 4)
            for (k in 1..300) {
                val value = maxOf(0, k * k - 3 * k + 1)
                val offset = (k - 1) * 4
                expected[offset] = (value and 0xff).toByte()
                expected[offset + 1] = ((value ushr 8) and 0xff).toByte()
                expected[offset + 2] = ((value ushr 16) and 0xff).toByte()
                expected[offset + 3] = ((value ushr 24) and 0xff).toByte()
            }

            val result = ParcelFileDescriptor.open(
                archiveFile,
                ParcelFileDescriptor.MODE_READ_ONLY
            ).use { input ->
                ParcelFileDescriptor.open(
                    outputFile,
                    ParcelFileDescriptor.MODE_READ_WRITE or
                        ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE
                ).use { output ->
                    NativeRarExtractor.extractFirstFileForTest(input.fd, output.fd)
                }
            }
            assertEquals(expected.size.toLong(), result.sizeBytes)
            assertEquals(
                "588870a2dade35c2650fbb7898c9a9c7f21fce7c281198604e8d0c9737f2c375",
                result.sha256
            )
            assertTrue(expected.contentEquals(outputFile.readBytes()))
            assertEquals(64, NativeRarExtractor.archiveSizeWidthBits())
            assertTrue("RAR5 support must be provided by official UnRAR.", NativeRarExtractor.formatCapabilities() and 2 != 0)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun parsesRar5HeaderWithoutFallingBackToJunrarAndRecognizesLargeLengthWidth() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "native-rar5-" + System.nanoTime()).apply { mkdirs() }
        val archiveFile = File(root, "rar5-no-database.rar")
        val encoded = "UmFyIRoHAQDz4YLrCwEFBwAGAQGAgIAATS800SUCAwuHAASHACC6fRl6gAAA" +
            "CUZJTEUxLlRYVAoDAgDwWYPlessBZmlsZTENCqOo3u8lAgMLhwAEhwAg48Nf" +
            "eIAAAAlGSUxFMi5UWFQKAwIAd+2G5XrLAWZpbGUyDQodd1ZRAwUEAA=="
        try {
            archiveFile.writeBytes(android.util.Base64.decode(encoded, android.util.Base64.DEFAULT))
            val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
            val error = runCatching { store.stageRar(Uri.fromFile(archiveFile)) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("لم يُعثر داخل أرشيف RAR"))
            assertEquals(64, NativeRarExtractor.archiveSizeWidthBits())
            assertTrue(NativeRarExtractor.formatCapabilities() and 2 != 0)
        } finally {
            root.deleteRecursively()
        }
    }


    /**
     * Fixture: libarchive/libarchive test_read_format_zip_deflate64.zip.uu.
     * Its regular entry is verified upstream as ZIP compression method 9 (Deflate64).
     * Rename the regular entry in-place to .db (same byte length) to exercise stageZip().
     */
    @Test
    fun stageZipExtractsRealDeflate64Method9DatabaseAndVerifiesContentHash() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val root = File(context.cacheDir, "native-zip-deflate64-" + System.nanoTime()).apply { mkdirs() }
        val archive = File(root, "method9-database.zip")
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        try {
            val uu = instrumentation.context.assets.open("test_read_format_zip_deflate64.zip.uu")
                .bufferedReader().use { it.readText() }
            val bytes = decodeUu(uu)
            val originalName = "abcabcabcabcabcabcabcabcabcabc.txt".toByteArray(Charsets.US_ASCII)
            val databaseName = "abcabcabcabcabcabcabcabcabcabcx.db".toByteArray(Charsets.US_ASCII)
            assertEquals(originalName.size, databaseName.size)
            assertEquals(2, replaceExactBytes(bytes, originalName, databaseName))
            archive.writeBytes(bytes)

            ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                assertEquals(9, NativeZipExtractor.firstRegularEntryCompressionMethodForTest(input.fd))
                assertEquals(64, NativeZipExtractor.archiveSizeWidthBits())
            }

            val expected = "abcabcabcabcabcabcabcabcabcabc".toByteArray(Charsets.US_ASCII)
            val staged = store.stage(Uri.fromFile(archive))
            try {
                assertEquals(30L, staged.sizeBytes)
                assertEquals(
                    "ebae678bcd141cc9b9d532b264f854096b645af41490c787218299e1bbc6510e",
                    staged.sha256
                )
                assertTrue(expected.contentEquals(staged.file.readBytes()))
            } finally {
                store.delete(staged.file)
            }
        } finally {
            archive.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun stageZipFallsBackToLibarchiveWhenNativeEocdDetectionFails() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "libarchive-eocd-fallback-" + System.nanoTime()).apply { mkdirs() }
        val archive = File(root, "fallback.zip")
        val expected = ByteArray(256 * 1024) { (it % 251).toByte() }
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("fallback.db"))
                zip.write(expected)
                zip.closeEntry()
            }
            // The strict manual parser rejects EOCD because the archive has trailing bytes.
            // The first local header still identifies method 8; libarchive must read it.
            FileOutputStream(archive, true).use { it.write(byteArrayOf(0x44, 0x41, 0x4c, 0x45)) }
            ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                assertEquals(-31, NativeZipExtractor.centralDirectoryDatabaseCompressionMethodForTest(input.fd))
                assertEquals(8, NativeZipExtractor.databaseCompressionMethod(input.fd))
            }
            val staged = store.stage(Uri.fromFile(archive))
            try {
                assertEquals(expected.size.toLong(), staged.sizeBytes)
                assertEquals(sha256(expected), staged.sha256)
                assertTrue(expected.contentEquals(staged.file.readBytes()))
            } finally {
                store.delete(staged.file)
            }
        } finally {
            root.deleteRecursively()
        }
    }


    @Test
    fun stageZipStreamsStandardZipFromNonSeekableSafDescriptor() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "libarchive-pipe-" + System.nanoTime()).apply { mkdirs() }
        val archive = File(root, "pipe-source.zip")
        val expected = ByteArray(384 * 1024) { (it * 13 % 251).toByte() }
        ZipOutputStream(archive.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("pipe-source.db"))
            zip.write(expected)
            zip.closeEntry()
        }
        val archiveBytes = archive.readBytes()
        var pipeWriter: Thread? = null
        val store = SqliteSourceFileStore(
            context.contentResolver,
            context.filesDir,
            context,
            openReadDescriptor = {
                val pipe = ParcelFileDescriptor.createPipe()
                pipeWriter = Thread({
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                        output.write(archiveBytes)
                    }
                }, "daleel-test-zip-pipe-writer").also { it.start() }
                pipe[0]
            }
        )
        try {
            val staged = store.stage(Uri.fromFile(archive))
            try {
                assertEquals(expected.size.toLong(), staged.sizeBytes)
                assertEquals(sha256(expected), staged.sha256)
                assertTrue(expected.contentEquals(staged.file.readBytes()))
            } finally {
                store.delete(staged.file)
            }
            pipeWriter?.join(10_000L)
            assertTrue("ZIP pipe producer must finish.", pipeWriter?.isAlive != true)
        } finally {
            pipeWriter?.interrupt()
            root.deleteRecursively()
        }
    }

    @Test
    fun extractsZip64StoredSqliteDatabaseThroughNativeArchiveReader() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "native-zip64-" + System.nanoTime()).apply { mkdirs() }
        val database = File(root, "source.db")
        val archive = File(root, "source.zip")
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        try {
            SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
                db.execSQL("CREATE TABLE zip64_probe(value TEXT NOT NULL)")
                db.execSQL("INSERT INTO zip64_probe(value) VALUES('ZIP64 verified')")
            }
            val expected = database.readBytes()
            archive.writeBytes(zip64Stored("nested/zip64_probe.db", expected))
            val staged = store.stage(Uri.fromFile(archive))
            try {
                assertEquals(expected.size.toLong(), staged.sizeBytes)
                assertEquals(sha256(expected), staged.sha256)
                assertTrue(expected.contentEquals(staged.file.readBytes()))
                assertEquals(64, NativeZipExtractor.archiveSizeWidthBits())
            } finally { store.delete(staged.file) }
        } finally {
            database.delete()
            archive.delete()
            root.deleteRecursively()
        }
    }



    @Test
    fun nativeZipParserReportsSpecificEocdFailureReasonCode() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "zip-reason-code-" + System.nanoTime()).apply { mkdirs() }
        val invalidArchive = File(root, "missing-eocd.zip")
        try {
            invalidArchive.writeBytes(ByteArray(128) { it.toByte() })
            val error = ParcelFileDescriptor.open(
                invalidArchive,
                ParcelFileDescriptor.MODE_READ_ONLY
            ).use { input ->
                runCatching {
                    NativeZipExtractor.databaseCompressionMethod(input.fd)
                }.exceptionOrNull()
            }
            assertTrue(
                "The UI-facing exception must expose the exact parser reason code.",
                error?.message.orEmpty().contains("ZIP-RSN-EOCD-NOT-FOUND/-31")
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun previewsFullSqliteSchemaFromZip64Deflate64WithoutInflatingTheDatabaseTail() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "schema-prefix-zip64-" + System.nanoTime()).apply { mkdirs() }
        val database = File(root, "logsdb.db")
        val archive = File(root, "logsdb-deflate64-zip64.zip")
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        val prefixLimit = 4L * 1024L * 1024L
        try {
            createSchemaPreviewDatabase(database)
            val originalBytes = database.readBytes()
            archive.writeBytes(zip64Deflate64("nested/logsdb.db", originalBytes))

            // Exercise full Method 9 extraction with totalDisks=0 before the bounded-prefix path.
            val fullStage = store.stage(Uri.fromFile(archive))
            try {
                assertEquals(originalBytes.size.toLong(), fullStage.sizeBytes)
                assertEquals(sha256(originalBytes), fullStage.sha256)
                assertTrue(originalBytes.contentEquals(fullStage.file.readBytes()))
            } finally {
                store.delete(fullStage.file)
            }

            ParcelFileDescriptor.open(archive, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                assertEquals(9, NativeZipExtractor.databaseCompressionMethod(input.fd))
            }
            val prefix = store.extractDatabasePrefix(Uri.fromFile(archive), prefixLimit)
            try {
                assertEquals(prefixLimit, prefix.prefixBytes)
                assertEquals(database.length(), prefix.logicalDatabaseSizeBytes)
                assertTrue("Only the bounded prefix may be decompressed.", prefix.prefixBytes < database.length())
                assertEquals(database.length(), prefix.file.length())

                val schema = ExternalSqliteExplorerRepository.inspectSchemaPrefix(prefix.file)
                val people = schema.tables.single { it.name == "people" }
                val phones = schema.tables.single { it.name == "phones" }
                assertTrue(people.columns.any { it.name == "display_name" })
                assertTrue(people.indexes.any { it.name == "idx_people_display_name" && it.unique })
                assertTrue(phones.columns.any { it.name == "person_id" })
                assertTrue(phones.indexes.any { it.name == "idx_phones_person" })
                assertTrue(schema.relationships.any {
                    it.childTable == "phones" && it.childColumn == "person_id" &&
                        it.parentTable == "people" && it.parentColumn == "person_id"
                })
            } finally {
                store.delete(prefix.file)
            }
        } finally {
            database.delete()
            archive.delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun previewsFullSqliteSchemaFromRar5WithoutExtractingTheDatabaseTail() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "schema-prefix-rar5-" + System.nanoTime()).apply { mkdirs() }
        val database = File(root, "logsdb.db")
        val archive = File(root, "logsdb-store.rar")
        val store = SqliteSourceFileStore(context.contentResolver, context.filesDir, context)
        val prefixLimit = 4L * 1024L * 1024L
        try {
            createSchemaPreviewDatabase(database)
            val originalBytes = database.readBytes()
            archive.writeBytes(rar5Stored("nested/logsdb.db", originalBytes))
            assertTrue(store.isRarArchive(Uri.fromFile(archive)))

            val prefix = store.extractDatabasePrefix(Uri.fromFile(archive), prefixLimit)
            try {
                assertEquals(prefixLimit, prefix.prefixBytes)
                assertEquals(database.length(), prefix.logicalDatabaseSizeBytes)
                assertTrue("UnRAR must stop after the requested prefix.", prefix.prefixBytes < database.length())
                assertEquals(database.length(), prefix.file.length())

                val schema = ExternalSqliteExplorerRepository.inspectSchemaPrefix(prefix.file)
                val people = schema.tables.single { it.name == "people" }
                val phones = schema.tables.single { it.name == "phones" }
                assertTrue(people.columns.any { it.name == "display_name" })
                assertTrue(people.indexes.any { it.name == "idx_people_display_name" && it.unique })
                assertTrue(phones.columns.any { it.name == "person_id" })
                assertTrue(phones.indexes.any { it.name == "idx_phones_person" })
                assertTrue(schema.relationships.any {
                    it.childTable == "phones" && it.childColumn == "person_id" &&
                        it.parentTable == "people" && it.parentColumn == "person_id"
                })
            } finally {
                store.delete(prefix.file)
            }
        } finally {
            database.delete()
            archive.delete()
            root.deleteRecursively()
        }
    }

    private fun createSchemaPreviewDatabase(file: File) {
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            db.execSQL("PRAGMA page_size=4096")
            db.execSQL(
                "CREATE TABLE people(person_id INTEGER PRIMARY KEY, display_name TEXT NOT NULL)"
            )
            db.execSQL("CREATE UNIQUE INDEX idx_people_display_name ON people(display_name)")
            db.execSQL(
                "CREATE TABLE phones(phone_id INTEGER PRIMARY KEY, person_id INTEGER NOT NULL " +
                    "REFERENCES people(person_id), phone TEXT NOT NULL)"
            )
            db.execSQL("CREATE INDEX idx_phones_person ON phones(person_id)")
            db.execSQL("CREATE TABLE filler(payload BLOB NOT NULL)")
            db.execSQL("INSERT INTO filler(payload) VALUES(zeroblob(12582912))")
        }
    }

    private fun zip64Deflate64(entryName: String, payload: ByteArray): ByteArray {
        val name = entryName.toByteArray(Charsets.UTF_8)
        val compressed = ByteArrayOutputStream().also { target ->
            val deflater = Deflater(Deflater.NO_COMPRESSION, true)
            try {
                DeflaterOutputStream(target, deflater, 1024 * 1024).use { it.write(payload) }
            } finally {
                deflater.end()
            }
        }.toByteArray()
        val crc = CRC32().also { it.update(payload) }.value
        val out = ByteArrayOutputStream()

        out.writeLe32(0x04034b50L); out.writeLe16(45); out.writeLe16(0); out.writeLe16(9)
        out.writeLe16(0); out.writeLe16(0); out.writeLe32(crc)
        out.writeLe32(0xffffffffL); out.writeLe32(0xffffffffL)
        out.writeLe16(name.size); out.writeLe16(20); out.write(name)
        out.writeLe16(1); out.writeLe16(16)
        out.writeLe64(payload.size.toLong()); out.writeLe64(compressed.size.toLong())
        out.write(compressed)

        val centralOffset = out.size().toLong()
        val central = ByteArrayOutputStream()
        central.writeLe32(0x02014b50L); central.writeLe16(45); central.writeLe16(45)
        central.writeLe16(0); central.writeLe16(9); central.writeLe16(0); central.writeLe16(0)
        central.writeLe32(crc); central.writeLe32(0xffffffffL); central.writeLe32(0xffffffffL)
        central.writeLe16(name.size); central.writeLe16(28); central.writeLe16(0)
        central.writeLe16(0); central.writeLe16(0); central.writeLe32(0x81a40000L)
        central.writeLe32(0xffffffffL); central.write(name)
        central.writeLe16(1); central.writeLe16(24)
        central.writeLe64(payload.size.toLong()); central.writeLe64(compressed.size.toLong())
        central.writeLe64(0L)
        val centralBytes = central.toByteArray()
        out.write(centralBytes)
        val centralSize = centralBytes.size.toLong()
        val zip64EndOffset = out.size().toLong()
        out.writeLe32(0x06064b50L); out.writeLe64(44L); out.writeLe16(45); out.writeLe16(45)
        out.writeLe32(0L); out.writeLe32(0L); out.writeLe64(1L); out.writeLe64(1L)
        out.writeLe64(centralSize); out.writeLe64(centralOffset)
        out.writeLe32(0x07064b50L); out.writeLe32(0L)
        out.writeLe64(zip64EndOffset); out.writeLe32(0L)
        out.writeLe32(0x06054b50L); out.writeLe16(0); out.writeLe16(0)
        out.writeLe16(0xffff); out.writeLe16(0xffff)
        out.writeLe32(0xffffffffL); out.writeLe32(0xffffffffL); out.writeLe16(0)
        return out.toByteArray()
    }

    private fun rar5Stored(entryName: String, payload: ByteArray): ByteArray {
        val name = entryName.toByteArray(Charsets.UTF_8)
        val crc = CRC32().also { it.update(payload) }.value
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00))

        val mainHeader = ByteArrayOutputStream().apply {
            writeRarVInt(1L) // HEAD_MAIN
            writeRarVInt(0L) // Header flags
            writeRarVInt(0L) // Archive flags
        }.toByteArray()
        writeRar5Block(out, mainHeader)

        val fileHeader = ByteArrayOutputStream().apply {
            writeRarVInt(2L) // HEAD_FILE
            writeRarVInt(2L) // HFL_DATA
            writeRarVInt(payload.size.toLong())
            writeRarVInt(4L) // FHFL_CRC32
            writeRarVInt(payload.size.toLong())
            writeRarVInt(0L) // File attributes
            writeLe32(crc)
            writeRarVInt(0L) // Store method, RAR5
            writeRarVInt(1L) // Unix host
            writeRarVInt(name.size.toLong())
            write(name)
        }.toByteArray()
        writeRar5Block(out, fileHeader)
        out.write(payload)

        val endHeader = ByteArrayOutputStream().apply {
            writeRarVInt(5L) // HEAD_ENDARC
            writeRarVInt(0L)
            writeRarVInt(0L)
        }.toByteArray()
        writeRar5Block(out, endHeader)
        return out.toByteArray()
    }

    private fun writeRar5Block(output: ByteArrayOutputStream, body: ByteArray) {
        val size = ByteArrayOutputStream().apply { writeRarVInt(body.size.toLong()) }.toByteArray()
        val crc = CRC32().also {
            it.update(size)
            it.update(body)
        }.value
        output.writeLe32(crc)
        output.write(size)
        output.write(body)
    }

    private fun ByteArrayOutputStream.writeRarVInt(value: Long) {
        var remaining = value
        while (true) {
            var current = (remaining and 0x7fL).toInt()
            remaining = remaining ushr 7
            if (remaining != 0L) current = current or 0x80
            write(current)
            if (remaining == 0L) break
        }
    }

    private fun replaceExactBytes(source: ByteArray, old: ByteArray, replacement: ByteArray): Int {
        require(old.isNotEmpty() && old.size == replacement.size)
        var matches = 0
        var index = 0
        while (index <= source.size - old.size) {
            var matched = true
            for (offset in old.indices) {
                if (source[index + offset] != old[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                replacement.copyInto(source, index)
                matches++
                index += old.size
            } else {
                index++
            }
        }
        return matches
    }

    private fun zip64Stored(entryName: String, payload: ByteArray): ByteArray {
        val name = entryName.toByteArray(Charsets.UTF_8)
        val crc = CRC32().also { it.update(payload) }.value
        val out = ByteArrayOutputStream()
        out.writeLe32(0x04034b50L); out.writeLe16(45); out.writeLe16(0); out.writeLe16(0)
        out.writeLe16(0); out.writeLe16(0); out.writeLe32(crc)
        out.writeLe32(0xffffffffL); out.writeLe32(0xffffffffL); out.writeLe16(name.size); out.writeLe16(20)
        out.write(name); out.writeLe16(1); out.writeLe16(16)
        out.writeLe64(payload.size.toLong()); out.writeLe64(payload.size.toLong()); out.write(payload)
        val cdOffset = out.size().toLong()
        val cd = ByteArrayOutputStream()
        cd.writeLe32(0x02014b50L); cd.writeLe16(0x031e); cd.writeLe16(45); cd.writeLe16(0)
        cd.writeLe16(0); cd.writeLe16(0); cd.writeLe16(0); cd.writeLe32(crc)
        cd.writeLe32(0xffffffffL); cd.writeLe32(0xffffffffL); cd.writeLe16(name.size); cd.writeLe16(28)
        cd.writeLe16(0); cd.writeLe16(0); cd.writeLe16(0); cd.writeLe32(0x81a40000L)
        cd.writeLe32(0xffffffffL); cd.write(name); cd.writeLe16(1); cd.writeLe16(24)
        cd.writeLe64(payload.size.toLong()); cd.writeLe64(payload.size.toLong()); cd.writeLe64(0L)
        val central = cd.toByteArray(); out.write(central)
        val cdSize = central.size.toLong(); val zip64End = out.size().toLong()
        out.writeLe32(0x06064b50L); out.writeLe64(44L); out.writeLe16(45); out.writeLe16(45)
        out.writeLe32(0L); out.writeLe32(0L); out.writeLe64(1L); out.writeLe64(1L)
        out.writeLe64(cdSize); out.writeLe64(cdOffset)
        out.writeLe32(0x07064b50L); out.writeLe32(0L); out.writeLe64(zip64End); out.writeLe32(1L)
        out.writeLe32(0x06054b50L); out.writeLe16(0); out.writeLe16(0); out.writeLe16(0xffff)
        out.writeLe16(0xffff); out.writeLe32(0xffffffffL); out.writeLe32(0xffffffffL); out.writeLe16(0)
        return out.toByteArray()
    }
    private fun ByteArrayOutputStream.writeLe16(v: Int) {
        write(v and 0xff); write((v ushr 8) and 0xff)
    }
    private fun ByteArrayOutputStream.writeLe32(v: Long) {
        for (i in 0 until 4) write(((v ushr (8 * i)) and 0xff).toInt())
    }
    private fun ByteArrayOutputStream.writeLe64(v: Long) {
        for (i in 0 until 8) write(((v ushr (8 * i)) and 0xff).toInt())
    }

    private fun rar4Stored(entryName: String, payload: ByteArray): ByteArray {
        val name = entryName.toByteArray(Charsets.US_ASCII)
        val header = ByteArray(32 + name.size)
        header[2] = 0x74
        writeUInt16(header, 3, 0x8020)
        writeUInt16(header, 5, header.size)
        writeUInt32(header, 7, payload.size.toLong())
        writeUInt32(header, 11, payload.size.toLong())
        header[15] = 0x02
        writeUInt32(header, 16, crc32(payload))
        writeUInt32(header, 20, 0L)
        header[24] = 0x1d
        header[25] = 0x30
        writeUInt16(header, 26, name.size)
        writeUInt32(header, 28, 0x20L)
        name.copyInto(header, 32)
        writeUInt16(header, 0, (crc32(header, 2) and 0xffffL).toInt())
        return ByteArrayOutputStream().apply {
            write(byteArrayOf(
                0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00,
                0xcf.toByte(), 0x90.toByte(), 0x73, 0x00, 0x00, 0x0d, 0x00,
                0x00, 0x00, 0x00, 0x00, 0x00, 0x00
            ))
            write(header)
            write(payload)
            write(byteArrayOf(0xc4.toByte(), 0x3d, 0x7b, 0x00, 0x40, 0x07, 0x00))
        }.toByteArray()
    }

    private fun crc32(bytes: ByteArray, offset: Int = 0): Long =
        CRC32().also { it.update(bytes, offset, bytes.size - offset) }.value

    private fun writeUInt16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xff).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xff).toByte()
    }

    private fun writeUInt32(bytes: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) bytes[offset + index] = ((value ushr (index * 8)) and 0xff).toByte()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun decodeUu(text: String): ByteArray {
        val output = ByteArrayOutputStream()
        var inPayload = false
        for (line in text.lineSequence()) {
            if (line.startsWith("begin ")) {
                inPayload = true
                continue
            }
            if (!inPayload) continue
            if (line == "end" || line == "`") break
            if (line.isEmpty()) continue

            val expectedLineBytes = (line[0].code - 32) and 0x3f
            var written = 0
            var index = 1
            while (written < expectedLineBytes && index + 3 < line.length) {
                val a = (line[index].code - 32) and 0x3f
                val b = (line[index + 1].code - 32) and 0x3f
                val c = (line[index + 2].code - 32) and 0x3f
                val d = (line[index + 3].code - 32) and 0x3f
                val decoded = byteArrayOf(
                    ((a shl 2) or (b ushr 4)).toByte(),
                    ((b shl 4) or (c ushr 2)).toByte(),
                    ((c shl 6) or d).toByte()
                )
                val amount = minOf(3, expectedLineBytes - written)
                output.write(decoded, 0, amount)
                written += amount
                index += 4
            }
            check(written == expectedLineBytes) { "Malformed upstream uuencoded RAR fixture." }
        }
        check(inPayload && output.size() > 0) { "RAR5 compressed fixture was empty." }
        return output.toByteArray()
    }

}
