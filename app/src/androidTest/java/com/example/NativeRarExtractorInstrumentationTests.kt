package com.example

import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.domain.importer.NativeRarExtractor
import com.example.domain.importer.SqliteSourceFileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class NativeRarExtractorInstrumentationTests {
    @Test
    fun nativeEngineRegistersRar4Rar5And64BitArchiveSizes() {
        val capabilities = NativeRarExtractor.formatCapabilities()
        assertTrue("RAR4 reader must be linked into the native engine.", capabilities and 1 != 0)
        assertTrue("RAR5 reader must be linked into the native engine.", capabilities and 2 != 0)
        assertEquals("Archive entry lengths must use a 64-bit libarchive type.", 64, NativeRarExtractor.archiveSizeWidthBits())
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
}
