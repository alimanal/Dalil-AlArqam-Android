package com.example.domain.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import com.github.junrar.exception.UnsupportedRarVersionException
import com.github.junrar.exception.UnsupportedDictionarySizeException
import com.github.junrar.exception.UnsupportedRarEncryptedException
import com.github.junrar.exception.WrongPasswordException
import com.github.junrar.rarfile.FileHeader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.UUID
import java.util.zip.ZipInputStream

private enum class SqliteSourceFormat { SQLITE, ZIP, RAR4, RAR5 }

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
        // The bytes, not the document extension or MIME type, determine the archive format.
        when (detectSourceFormat(uri)) {
            SqliteSourceFormat.ZIP -> return@withContext stageZip(uri, onProgress)
            SqliteSourceFormat.RAR4 -> return@withContext stageRar(uri, onProgress, isRar5 = false)
            SqliteSourceFormat.RAR5 -> return@withContext stageRar(uri, onProgress, isRar5 = true)
            SqliteSourceFormat.SQLITE -> Unit
        }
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
        val initialFree = availableBytes(context, directory)
        check(initialFree > MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
            "مساحة التخزين غير كافية لبدء استخراج قاعدة البيانات."
        }

        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var extracted = 0L
        var nextSpaceCheckBytes = SPACE_CHECK_INTERVAL_BYTES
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
                    val isDatabase = !entry.isDirectory && isArchiveDatabaseName(entry.name)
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
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                extracted += count
                                if (extracted >= nextSpaceCheckBytes) {
                                    if (availableBytes(context, directory) < MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                                        throw IllegalStateException(
                                            "نفدت مساحة التخزين الآمنة أثناء استخراج القاعدة؛ أُلغيت العملية."
                                        )
                                    }
                                    nextSpaceCheckBytes = nextStorageCheck(extracted)
                                }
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


    /**
     * Streams the first .db/.sqlite/.sqlite3 entry from a RAR4 or RAR5 archive.
     * Archive entry names are validated but never used as output paths.
     */
    suspend fun stageRar(
        uri: Uri,
        onProgress: (extractedBytes: Long) -> Unit = {},
        isRar5: Boolean? = null
    ): StagedSource = withContext(Dispatchers.IO) {
        val directory = File(filesDir, SOURCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs()) {
            "تعذر إنشاء مساحة تخزين قاعدة البيانات."
        }
        check(availableBytes(context, directory) > MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
            "مساحة التخزين غير كافية لبدء استخراج قاعدة البيانات من RAR."
        }

        val detectedFormat = detectSourceFormat(uri)
        val detectedRar5 = isRar5 ?: (detectedFormat == SqliteSourceFormat.RAR5)
        require(detectedFormat == SqliteSourceFormat.RAR4 || detectedFormat == SqliteSourceFormat.RAR5) {
            "الملف المحدد ليس أرشيف RAR صالحاً وفق توقيع RAR4 أو RAR5."
        }

        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        val digest = MessageDigest.getInstance("SHA-256")
        var extracted = 0L
        var nextSpaceCheckBytes = SPACE_CHECK_INTERVAL_BYTES
        try {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح ملف RAR المحدد.")
            val archiveOptions = ArchiveOptions.builder()
                .maxDictionarySize(MAX_RAR_DICTIONARY_BYTES)
                .build()
            Archive(input, archiveOptions).use { archive ->
                if (archive.isPasswordProtected()) {
                    throw IllegalArgumentException(RAR_PASSWORD_MESSAGE)
                }

                var databaseHeader: FileHeader? = null
                for (header in archive.getFileHeaders()) {
                    currentCoroutineContext().ensureActive()
                    val entryName = header.getFileName()
                    require(header.getRedirection() == null) {
                        "يحتوي أرشيف RAR على رابط رمزي أو إعادة توجيه غير مدعومة: " + entryName
                    }
                    require(isSafeZipEntryName(entryName)) {
                        "يحتوي أرشيف RAR على مسار غير آمن: " + entryName
                    }
                    if (databaseHeader == null && !header.isDirectory() &&
                        isArchiveDatabaseName(entryName)
                    ) {
                        databaseHeader = header
                    }
                }

                val selectedHeader = databaseHeader ?: throw IllegalArgumentException(
                    "لم يُعثر داخل أرشيف RAR على ملف قاعدة بيانات بامتداد .db أو .sqlite أو .sqlite3."
                )
                require(!selectedHeader.isEncrypted()) { RAR_PASSWORD_MESSAGE }
                require(!selectedHeader.isSplitBefore() && !selectedHeader.isSplitAfter()) {
                    "أرشيف RAR متعدد الأجزاء؛ اختر مجموعة الأجزاء كاملة أو ملف RAR غير مقسّم."
                }

                archive.getInputStream(selectedHeader).use { entryInput ->
                    FileOutputStream(partial).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = entryInput.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            extracted += count
                            if (extracted >= nextSpaceCheckBytes) {
                                if (availableBytes(context, directory) < MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                                    throw IllegalStateException(
                                        "نفدت مساحة التخزين الآمنة أثناء استخراج RAR؛ أُوقف الاستخراج وحُذفت النسخة الجزئية."
                                    )
                                }
                                nextSpaceCheckBytes = nextStorageCheck(extracted)
                            }
                            onProgress(extracted)
                        }
                        output.fd.sync()
                    }
                }
            }

            require(extracted >= MIN_SQLITE_FILE_BYTES) {
                "ملف قاعدة البيانات داخل أرشيف RAR أقصر من أن يكون صالحاً."
            }
            // SQLCipher has an opaque header; the existing SQLCipher inspection path authenticates
            // it with the supplied database passphrase after this byte-preserving extraction.
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) {
                    "ترويسة SQLite في الملف المستخرج من RAR غير مكتملة."
                }
            }
            currentCoroutineContext().ensureActive()
            check(partial.renameTo(completed)) {
                "تعذر تثبيت قاعدة البيانات المستخرجة من RAR في التخزين الداخلي."
            }
            check(completed.length() == extracted) {
                "حجم قاعدة البيانات المستخرجة من RAR لا يطابق عدد البايتات؛ أُلغيت عملية التسجيل."
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            StagedSource(completed, uri.toString(), extracted, hash)
        } catch (error: Throwable) {
            partial.delete()
            completed.delete()
            when (error) {
                is CancellationException -> throw error
                is IllegalArgumentException -> throw error
                is IllegalStateException -> {
                    if (error.message.orEmpty().contains("مساحة التخزين") ||
                        error.message == "تعذر فتح ملف RAR المحدد."
                    ) throw error
                    throw IllegalArgumentException(rarReadErrorMessage(detectedRar5), error)
                }
                is UnsupportedDictionarySizeException -> throw IllegalArgumentException(
                    "يتطلب هذا الأرشيف ذاكرة فك ضغط تتجاوز الحد الآمن البالغ 256 MiB على الجهاز؛ أُلغيت العملية دون اعتماد الملف.",
                    error
                )
                is UnsupportedRarVersionException -> throw IllegalArgumentException(
                    "إصدار RAR5 غير مدعوم من مكتبة فك الضغط الحالية؛ حدّث التطبيق أو فك الأرشيف خارجياً.",
                    error
                )
                is WrongPasswordException, is UnsupportedRarEncryptedException -> throw IllegalArgumentException(
                    RAR_PASSWORD_MESSAGE,
                    error
                )
                else -> throw IllegalArgumentException(rarReadErrorMessage(detectedRar5), error)
            }
        }
    }

    private suspend fun detectSourceFormat(uri: Uri): SqliteSourceFormat =
        withContext(Dispatchers.IO) {
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("تعذر فتح الملف المحدد لفحص توقيعه.")
            input.use { source ->
                val signature = ByteArray(8)
                var offset = 0
                while (offset < signature.size) {
                    val count = source.read(signature, offset, signature.size - offset)
                    if (count < 0) break
                    if (count == 0) continue
                    offset += count
                }
                when {
                    offset >= RAR5_MAGIC.size &&
                        signature.copyOfRange(0, RAR5_MAGIC.size).contentEquals(RAR5_MAGIC) ->
                        SqliteSourceFormat.RAR5
                    offset >= RAR4_MAGIC.size &&
                        signature.copyOfRange(0, RAR4_MAGIC.size).contentEquals(RAR4_MAGIC) ->
                        SqliteSourceFormat.RAR4
                    offset >= 4 && signature[0] == 0x50.toByte() &&
                        signature[1] == 0x4b.toByte() &&
                        (signature[2] == 0x03.toByte() || signature[2] == 0x05.toByte() ||
                            signature[2] == 0x07.toByte()) ->
                        SqliteSourceFormat.ZIP
                    else -> SqliteSourceFormat.SQLITE
                }
            }
        }

    private fun isArchiveDatabaseName(entryName: String): Boolean {
        val name = entryName.replace('\\', '/').substringAfterLast('/')
        val extension = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        return extension in setOf("db", "sqlite", "sqlite3")
    }

    private fun nextStorageCheck(extractedBytes: Long): Long =
        if (extractedBytes > Long.MAX_VALUE - SPACE_CHECK_INTERVAL_BYTES) Long.MAX_VALUE
        else extractedBytes + SPACE_CHECK_INTERVAL_BYTES

    private fun rarReadErrorMessage(isRar5: Boolean): String =
        if (isRar5) {
            "تعذر قراءة أرشيف RAR5. تحقق من سلامة الأرشيف أو أن بنية الضغط غير مدعومة."
        } else {
            "تعذر قراءة أرشيف RAR4. تحقق من سلامة الأرشيف وأنه غير تالف."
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
        private const val MAX_RAR_DICTIONARY_BYTES = 256L * 1024L * 1024L
        private const val RAR_PASSWORD_MESSAGE =
            "أرشيف RAR محمي بكلمة مرور. فك حماية الأرشيف ثم أعد اختياره؛ لا تُستخدم كلمة مرور SQLCipher لفك ضغط RAR."
        private val RAR4_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00)
        private val RAR5_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00)
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val SPACE_CHECK_INTERVAL_BYTES = 64L * 1024L * 1024L
        private const val MIN_SQLITE_FILE_BYTES = 16L
        private const val SQLITE_HEADER_BYTES = 100L
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 64L * 1024L * 1024L
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
