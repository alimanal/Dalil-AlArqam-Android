package com.example.domain.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Copies a SAF-selected SQLite file to durable app-private storage using bounded memory.
 * The original document is only read. A completed file is atomically promoted from .part.
 */
class SqliteSourceFileStore(
    private val contentResolver: ContentResolver,
    private val filesDir: File,
    private val context: Context? = null,
    private val availableBytes: (Context?, File) -> Long = StorageSpace::availableBytes
) {
    data class StagedSource(
        val file: File,
        val originalUri: String,
        val sizeBytes: Long,
        val sha256: String
    )

    suspend fun stage(
        uri: Uri,
        expectedSizeBytes: Long = -1L,
        onProgress: (copiedBytes: Long) -> Unit = {}
    ): StagedSource = withContext(Dispatchers.IO) {
        val directory = File(filesDir, SOURCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs()) {
            "تعذر إنشاء مساحة تخزين قاعدة البيانات."
        }
        val reserve = MIN_FREE_SPACE_AFTER_STAGING_BYTES
        val initialFree = availableBytes(context, directory)
        if (expectedSizeBytes > 0L && expectedSizeBytes + reserve > initialFree) {
            throw IllegalStateException(
                "مساحة التخزين غير كافية لنسخ قاعدة البيانات بأمان. " +
                    "الحجم ${formatSize(expectedSizeBytes)} والمتاح ${formatSize(initialFree)}."
            )
        }

        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var copied = 0L
        var nextSpaceCheckBytes = SPACE_CHECK_INTERVAL_BYTES
        val digest = MessageDigest.getInstance("SHA-256")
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
                        digest.update(buffer, 0, count)
                        copied += count
                        if (copied >= nextSpaceCheckBytes) {
                            // StorageManager.getAllocatableBytes() is comparatively expensive.
                            // Re-check at a coarse interval; write failures still abort and clean
                            // the partial file immediately if storage is exhausted between checks.
                            if (availableBytes(context, directory) < reserve) {
                                throw IllegalStateException(
                                    "نفدت مساحة التخزين الآمنة أثناء النسخ؛ أُوقف النسخ وحُذفت النسخة الجزئية."
                                )
                            }
                            nextSpaceCheckBytes = if (copied > Long.MAX_VALUE - SPACE_CHECK_INTERVAL_BYTES) {
                                Long.MAX_VALUE
                            } else {
                                copied + SPACE_CHECK_INTERVAL_BYTES
                            }
                        }
                        onProgress(copied)
                    }
                    output.fd.sync()
                }
            }
            currentCoroutineContext().ensureActive()
            require(copied >= MIN_SQLITE_FILE_BYTES) {
                "الملف أقصر من أن يكون قاعدة SQLite صالحة."
            }
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) {
                    "ترويسة SQLite غير مكتملة."
                }
            }
            check(partial.renameTo(completed)) {
                "تعذر تثبيت نسخة قاعدة البيانات في التخزين الداخلي."
            }
            // Verify the durable file, not only the number of bytes read from SAF.
            // A source DB is stored byte-for-byte: no rewrite, compression or row conversion.
            check(completed.length() == copied) {
                "حجم النسخة المحفوظة لا يطابق عدد البايتات المنسوخة؛ أُلغيت عملية التسجيل."
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            StagedSource(completed, uri.toString(), copied, hash)
        } catch (error: Throwable) {
            partial.delete()
            completed.delete()
            throw error
        }
    }

    /**
     * Extracts the single .db entry from a SAF-selected ZIP into app-private storage.
     * ZIP paths are validated even though entries are never written using their archive paths.
     * Other archive entries are streamed past without being materialized.
     */
    suspend fun stageZip(
        uri: Uri,
        onProgress: (extractedBytes: Long) -> Unit = {}
    ): StagedSource = withContext(Dispatchers.IO) {
        val directory = File(filesDir, SOURCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs()) {
            "تعذر إنشاء مساحة تخزين قاعدة البيانات."
        }
        check(StorageSpace.availableBytes(context, directory) > MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
            "مساحة التخزين غير كافية لبدء استخراج قاعدة البيانات."
        }

        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var extracted = 0L
        var databaseEntryFound = false
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف ZIP المحدد.")
            ZipInputStream(input).use { zip ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = zip.nextEntry ?: break
                    require(isSafeZipEntryName(entry.name)) {
                        "يحتوي الأرشيف على مسار غير آمن: ${entry.name}"
                    }
                    val isDatabase = !entry.isDirectory &&
                        entry.name.substringAfterLast('/').endsWith(".db", ignoreCase = true)
                    if (isDatabase) {
                        require(!databaseEntryFound) {
                            "يحتوي الأرشيف على أكثر من ملف قاعدة بيانات .db؛ اختر أرشيفًا يحتوي قاعدة واحدة."
                        }
                        databaseEntryFound = true
                        FileOutputStream(partial).use { output ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val count = zip.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                if (StorageSpace.availableBytes(context, directory) < count.toLong() + MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                                    throw IllegalStateException(
                                        "نفدت مساحة التخزين الآمنة أثناء استخراج القاعدة؛ أُلغيت العملية."
                                    )
                                }
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                extracted += count
                                onProgress(extracted)
                            }
                            output.fd.sync()
                        }
                    } else {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = zip.read(buffer)
                            if (count < 0) break
                        }
                    }
                    zip.closeEntry()
                }
            }
            require(databaseEntryFound) {
                "لم يُعثر داخل الأرشيف على ملف بامتداد .db."
            }
            require(extracted >= MIN_SQLITE_FILE_BYTES) {
                "ملف قاعدة البيانات المستخرج أقصر من أن يكون صالحًا."
            }
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) {
                    "ترويسة SQLite في الملف المستخرج غير مكتملة."
                }
            }
            currentCoroutineContext().ensureActive()
            check(partial.renameTo(completed)) {
                "تعذر تثبيت نسخة قاعدة البيانات المستخرجة في التخزين الداخلي."
            }
            // For ZIP imports, compare against the extracted .db entry size (not ZIP size).
            check(completed.length() == extracted) {
                "حجم قاعدة البيانات المستخرجة لا يطابق عدد البايتات المستخرجة؛ أُلغيت عملية التسجيل."
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            StagedSource(completed, uri.toString(), extracted, hash)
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

        // SQLite may leave journals beside a database. Remove them even if the main
        // file has already disappeared, otherwise a seemingly deleted import can keep
        // consuming substantial private storage.
        val artifacts = listOf(
            File(target.parentFile, target.name + "-wal"),
            File(target.parentFile, target.name + "-shm"),
            File(target.parentFile, target.name + "-journal"),
            target
        )
        artifacts.forEach { artifact ->
            if (artifact.exists() && !artifact.delete()) return false
        }
        return artifacts.none { it.exists() }
    }

    fun listStagedSources(): List<File> =
        File(filesDir, SOURCE_DIRECTORY).listFiles()
            ?.filter { it.isFile && it.extension == "db" }
            ?.sortedBy { it.name }
            .orEmpty()

    private fun isPlaintextSqlite(file: File): Boolean {
        if (file.length() < SQLITE_MAGIC.size) return false
        val header = ByteArray(SQLITE_MAGIC.size)
        file.inputStream().use { input -> if (input.read(header) != header.size) return false }
        return header.contentEquals(SQLITE_MAGIC)
    }

    private fun formatSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes بايت"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(java.util.Locale.US, "%.1f MB", mb)
    }

    companion object {
        internal fun isSafeZipEntryName(name: String): Boolean {
            if (name.isBlank() || name.indexOf('\u0000') >= 0) return false
            val normalized = name.replace('\\', '/')
            if (normalized.startsWith('/') || Regex("^[A-Za-z]:").containsMatchIn(normalized)) return false
            return normalized.split('/').none { it == ".." }
        }

        private const val SOURCE_DIRECTORY = "sqlite-sources"
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val SPACE_CHECK_INTERVAL_BYTES = 64L * 1024L * 1024L
        private const val MIN_SQLITE_FILE_BYTES = 16L
        private const val SQLITE_HEADER_BYTES = 100L
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 64L * 1024L * 1024L
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
