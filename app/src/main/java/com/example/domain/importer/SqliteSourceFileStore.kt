package com.example.domain.importer

import android.content.ContentResolver
import android.net.Uri
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * Copies a SAF-selected SQLite file to durable app-private storage using bounded memory.
 *
 * SQLite's Android API opens databases by filesystem path, not by an arbitrary SAF stream.
 * Keeping this staged copy in filesDir (not cacheDir) makes it survive process death/reboot.
 * The user's original document is never opened for writing or modified.
 */
class SqliteSourceFileStore(
    private val contentResolver: ContentResolver,
    private val filesDir: File
) {
    data class StagedSource(
        val file: File,
        val originalUri: String,
        val sizeBytes: Long
    )

    suspend fun stage(
        uri: Uri,
        onProgress: (copiedBytes: Long) -> Unit = {}
    ): StagedSource = withContext(Dispatchers.IO) {
        val directory = File(filesDir, SOURCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs()) {
            "تعذر إنشاء مساحة تخزين قاعدة البيانات."
        }
        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var copied = 0L
        try {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف قاعدة البيانات المحدد.")
            input.use { source ->
                FileOutputStream(partial).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(buffer, 0, count)
                        copied += count
                        onProgress(copied)
                    }
                    output.fd.sync()
                }
            }
            currentCoroutineContext().ensureActive()
            require(copied >= MIN_SQLITE_FILE_BYTES) {
                "الملف أقصر من أن يكون قاعدة SQLite صالحة."
            }
            // A plaintext SQLite header is checked here. Non-standard headers may be SQLCipher;
            // detailed validation/decryption remains the importer's responsibility.
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) { "ترويسة SQLite غير مكتملة." }
            }
            check(partial.renameTo(completed)) { "تعذر تثبيت نسخة قاعدة البيانات في التخزين الداخلي." }
            StagedSource(completed, uri.toString(), copied)
        } catch (error: Throwable) {
            partial.delete()
            completed.delete()
            throw error
        }
    }

    fun delete(stagedFile: File): Boolean {
        val root = File(filesDir, SOURCE_DIRECTORY).canonicalFile
        val target = stagedFile.canonicalFile
        require(target.parentFile == root) { "لا يمكن حذف ملف خارج مجلد مصادر SQLite." }
        return !target.exists() || target.delete()
    }

    fun listStagedSources(): List<File> =
        File(filesDir, SOURCE_DIRECTORY).listFiles()
            ?.filter { it.isFile && it.extension == "db" }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun isPlaintextSqlite(file: File): Boolean {
        if (file.length() < SQLITE_HEADER_BYTES) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        file.inputStream().use { input -> if (input.read(header) != header.size) return false }
        return header.contentEquals(SQLITE_MAGIC)
    }

    companion object {
        private const val SOURCE_DIRECTORY = "sqlite-sources"
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val MIN_SQLITE_FILE_BYTES = 16L
        private const val SQLITE_HEADER_BYTES = 100
        private val SQLITE_MAGIC = "SQLite format 3\\u0000".toByteArray(Charsets.US_ASCII)
    }
}
