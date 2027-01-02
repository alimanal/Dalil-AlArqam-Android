package com.example.domain.importer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.UUID
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import me.zhanghai.android.libarchive.ArchiveException

private enum class SqliteSourceFormat { SQLITE, ZIP, RAR4, RAR5 }

/**
 * Copies a SAF-selected SQLite file to durable app-private storage using bounded memory.
 * The original document is only read. A completed file is atomically promoted from .part.
 */
class SqliteSourceFileStore(
    private val contentResolver: ContentResolver,
    private val filesDir: File,
    private val context: Context? = null,
    private val availableBytes: (Context?, File) -> Long = StorageSpace::availableBytes,
    private val openReadDescriptor: (Uri) -> ParcelFileDescriptor? = { uri -> contentResolver.openFileDescriptor(uri, "r") }
) {
    data class StagedSource(
        val file: File,
        val originalUri: String,
        val sizeBytes: Long,
        val sha256: String
    )

    data class PrefixStagedSource(
        val file: File,
        val originalUri: String,
        val prefixBytes: Long,
        val logicalDatabaseSizeBytes: Long,
        val prefixSha256: String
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
        check(directory.exists() || directory.mkdirs()) { "تعذر إنشاء مساحة تخزين قاعدة البيانات." }
        check(availableBytes(context, directory) > MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
            "مساحة التخزين غير كافية لبدء استخراج قاعدة البيانات."
        }
        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var extracted = 0L
        var nextSpaceCheckBytes = SPACE_CHECK_INTERVAL_BYTES
        var streamedSha256 = ""
        val coroutineContext = currentCoroutineContext()
        try {
            val input = openReadDescriptor(uri)
                ?: throw IllegalStateException("تعذر فتح ملف ZIP المحدد.")
            input.use { source ->
                FileOutputStream(partial).use { output ->
                    var reportedProgressBytes = 0L
                    val progress = NativeZipExtractor.ProgressListener { bytes ->
                        coroutineContext.ensureActive()
                        if (bytes > reportedProgressBytes) {
                            reportedProgressBytes = bytes
                            onProgress(bytes)
                        }
                        if (bytes >= nextSpaceCheckBytes) {
                            check(availableBytes(context, directory) >= MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                                "نفدت مساحة التخزين الآمنة أثناء استخراج ZIP."
                            }
                            nextSpaceCheckBytes = nextStorageCheck(bytes)
                        }
                    }
                    // Pipe-backed SAF descriptors cannot be inspected with pread/lseek.
                    // Select the sequential libarchive reader before calling any native ZIP probe.
                    val seekableSource = isSeekableDescriptor(source)
                    val detectedCompressionMethod =
                        if (seekableSource) {
                            NativeZipExtractor.databaseCompressionMethodFromCentralDirectory(source.fd)
                        } else {
                            null
                        }
                    val nativePreferred =
                        seekableSource && (
                            detectedCompressionMethod == 0 ||
                                detectedCompressionMethod == 8 ||
                                detectedCompressionMethod == NativeZipExtractor.DEFLATE64_METHOD
                            )
                    val expectedUncompressedSize = if (seekableSource) {
                        runCatching {
                            NativeZipExtractor.databaseUncompressedSizeBytes(source.fd)
                        }.getOrNull()?.takeIf { it > 0L }
                    } else {
                        null
                    }
                    if (expectedUncompressedSize != null) {
                        val freeBytes = availableBytes(context, directory)
                        check(freeBytes >= expectedUncompressedSize &&
                            freeBytes - expectedUncompressedSize >= MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                            "مساحة التخزين غير كافية لحجز حجم قاعدة البيانات بعد فك ZIP."
                        }
                        if (!nativePreferred) {
                            ParcelFileDescriptor.dup(output.fd).use { target ->
                                NativeZipExtractor.reserveOutput(target.fd, expectedUncompressedSize)
                            }
                        }
                    }
                    fun resetPartialOutput() {
                        output.channel.truncate(0L)
                        output.channel.position(0L)
                        extracted = 0L
                        streamedSha256 = ""
                    }
                    val result = when {
                        !seekableSource -> {
                            // SAF may expose a pipe rather than a seekable document FD.
                            // Stream forward using libarchive; do not call native random-access code.
                            extractZipWithLibarchive(source.fd, output, progress, streamable = true)
                        }
                        nativePreferred -> {
                            // Stored, Deflate and Deflate64 retain the three-thread native pipeline.
                            ParcelFileDescriptor.dup(output.fd).use { target ->
                                NativeZipExtractor.extractDatabaseParallel(
                                    source.fd, target.fd, progress
                                )
                            }
                        }
                        else -> {
                            var usedNativeFallback = false
                            val libarchiveResult = try {
                                extractZipWithLibarchive(
                                    source.fd, output, progress, streamable = false
                                )
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                val fallbackMethod = runCatching {
                                    NativeZipExtractor.databaseCompressionMethod(source.fd)
                                }.getOrNull()
                                if (fallbackMethod == NativeZipExtractor.DEFLATE64_METHOD ||
                                    isDeflate64Unsupported(error)
                                ) {
                                    resetPartialOutput()
                                    usedNativeFallback = true
                                    ParcelFileDescriptor.dup(output.fd).use { target ->
                                        NativeZipExtractor.extractDatabaseParallel(
                                            source.fd, target.fd, progress
                                        )
                                    }
                                } else if (error is ArchiveException) {
                                    // A seekable libarchive open may reject an otherwise
                                    // forward-readable ZIP (for example, one with a trailing stub).
                                    resetPartialOutput()
                                    rewindDescriptor(source)
                                    try {
                                        extractZipWithLibarchive(
                                            source.fd, output, progress, streamable = true
                                        )
                                    } catch (streamError: Exception) {
                                        throw IllegalArgumentException(
                                            streamError.message ?: error.message
                                                ?: "تعذر قراءة أرشيف ZIP بالتدفق الأمامي.",
                                            streamError
                                        )
                                    }
                                } else {
                                    throw error
                                }
                            }
                            if (!usedNativeFallback &&
                                libarchiveResult.sizeBytes < MIN_SQLITE_FILE_BYTES
                            ) {
                                val fallbackMethod = runCatching {
                                    NativeZipExtractor.databaseCompressionMethod(source.fd)
                                }.getOrNull()
                                if (fallbackMethod == NativeZipExtractor.DEFLATE64_METHOD) {
                                    resetPartialOutput()
                                    ParcelFileDescriptor.dup(output.fd).use { target ->
                                        NativeZipExtractor.extractDatabaseParallel(
                                            source.fd, target.fd, progress
                                        )
                                    }
                                } else {
                                    libarchiveResult
                                }
                            } else {
                                libarchiveResult
                            }
                        }
                    }
                    extracted = result.sizeBytes
                    streamedSha256 = result.sha256
                    if (extracted > reportedProgressBytes) progress.onProgress(extracted)
                    output.channel.truncate(extracted)
                    output.fd.sync()
                }
            }
            require(extracted >= MIN_SQLITE_FILE_BYTES) {
                "ملف قاعدة البيانات داخل أرشيف ZIP أقصر من أن يكون صالحاً."
            }
            require(partial.isFile && partial.length() == extracted) {
                "حجم قاعدة البيانات المستخرجة من ZIP لا يطابق عدد البايتات."
            }
            require(streamedSha256.length == 64) { "لم يُرجع محرك ZIP بصمة SHA-256 كاملة." }
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) {
                    "ترويسة SQLite في الملف المستخرج غير مكتملة."
                }
            }
            coroutineContext.ensureActive()
            check(partial.renameTo(completed)) { "تعذر تثبيت قاعدة البيانات المستخرجة من ZIP." }
            check(completed.length() == extracted) { "حجم قاعدة البيانات المستخرجة من ZIP غير مطابق." }
            StagedSource(completed, uri.toString(), extracted, streamedSha256)
        } catch (error: Throwable) {
            partial.delete()
            completed.delete()
            when (error) {
                is CancellationException -> throw error
                is ArchiveException -> throw IllegalArgumentException(
                    error.message ?: "تعذر قراءة أرشيف ZIP عبر libarchive.", error
                )
                is IllegalArgumentException -> throw error
                is IllegalStateException -> throw error
                else -> throw IllegalArgumentException(
                    "تعذر قراءة أرشيف ZIP الأصلي؛ تحقق من سلامة الأرشيف أو طريقة الضغط أو التشفير.",
                    error
                )
            }
        }
    }

    /**
     * Extracts only the leading SQLite pages needed for schema inspection. The staged file is
     * sparsely extended to the page count declared in the SQLite header so the read-only SQLite
     * pager can open it without materializing the remaining database bytes.
     *
     * This is a schema-preview path, not an integrity check: the unconsumed archive tail and its
     * final CRC/hash cannot be verified until the normal full extraction path is used.
     */
    suspend fun extractDatabasePrefix(
        uri: Uri,
        maxPrefixBytes: Long = DEFAULT_SCHEMA_PREFIX_BYTES
    ): PrefixStagedSource = withContext(Dispatchers.IO) {
        require(maxPrefixBytes in MIN_SCHEMA_PREFIX_BYTES..MAX_SCHEMA_PREFIX_BYTES) {
            "حجم بادئة معاينة مخطط SQLite خارج الحدود المسموح بها."
        }
        val format = detectSourceFormat(uri)
        require(format != SqliteSourceFormat.SQLITE || maxPrefixBytes >= SQLITE_HEADER_BYTES) {
            "بادئة SQLite أصغر من الترويسة المطلوبة."
        }
        val directory = File(filesDir, SOURCE_DIRECTORY)
        check(directory.exists() || directory.mkdirs()) {
            "تعذر إنشاء مساحة معاينة مخطط قاعدة البيانات."
        }
        val partial = File(directory, "${UUID.randomUUID()}.schema-preview.part")
        var prefixBytes = 0L
        var sha256 = ""
        try {
            when (format) {
                SqliteSourceFormat.ZIP -> {
                    val input = openReadDescriptor(uri)
                        ?: throw IllegalStateException("تعذر فتح أرشيف ZIP لمعاينة المخطط.")
                    input.use { source ->
                        FileOutputStream(partial).use { output ->
                            val seekableSource = isSeekableDescriptor(source)
                            var usedNativeFallback = false
                            val libarchiveResult = try {
                                extractZipPrefixWithLibarchive(
                                    source.fd, output, maxPrefixBytes, streamable = !seekableSource
                                )
                            } catch (error: Exception) {
                                if (error is CancellationException) throw error
                                val fallbackMethod = if (seekableSource) {
                                    runCatching {
                                        NativeZipExtractor.databaseCompressionMethod(source.fd)
                                    }.getOrNull()
                                } else {
                                    null
                                }
                                if (seekableSource && (
                                        fallbackMethod == NativeZipExtractor.DEFLATE64_METHOD ||
                                            isDeflate64Unsupported(error)
                                    )
                                ) {
                                    output.channel.truncate(0L)
                                    output.channel.position(0L)
                                    usedNativeFallback = true
                                    ParcelFileDescriptor.dup(output.fd).use { target ->
                                        NativeZipExtractor.extractDatabaseDeflate64Prefix(
                                            source.fd, target.fd, maxPrefixBytes
                                        )
                                    }
                                } else if (seekableSource && error is ArchiveException) {
                                    output.channel.truncate(0L)
                                    output.channel.position(0L)
                                    rewindDescriptor(source)
                                    try {
                                        extractZipPrefixWithLibarchive(
                                            source.fd, output, maxPrefixBytes, streamable = true
                                        )
                                    } catch (streamError: Exception) {
                                        throw IllegalArgumentException(
                                            streamError.message ?: error.message
                                                ?: "تعذر قراءة أرشيف ZIP لمعاينة المخطط بالتدفق الأمامي.",
                                            streamError
                                        )
                                    }
                                } else {
                                    throw error
                                }
                            }
                            val result = if (
                                seekableSource && !usedNativeFallback &&
                                libarchiveResult.sizeBytes < minOf(maxPrefixBytes, SQLITE_HEADER_BYTES)
                            ) {
                                val fallbackMethod = runCatching {
                                    NativeZipExtractor.databaseCompressionMethod(source.fd)
                                }.getOrNull()
                                if (fallbackMethod == NativeZipExtractor.DEFLATE64_METHOD) {
                                    output.channel.truncate(0L)
                                    output.channel.position(0L)
                                    ParcelFileDescriptor.dup(output.fd).use { target ->
                                        NativeZipExtractor.extractDatabaseDeflate64Prefix(
                                            source.fd, target.fd, maxPrefixBytes
                                        )
                                    }
                                } else {
                                    libarchiveResult
                                }
                            } else {
                                libarchiveResult
                            }
                            prefixBytes = result.sizeBytes
                            sha256 = result.sha256
                            output.fd.sync()
                        }
                    }
                }
                SqliteSourceFormat.RAR4, SqliteSourceFormat.RAR5 -> {
                    val input = contentResolver.openFileDescriptor(uri, "r")
                        ?: throw IllegalStateException("تعذر فتح أرشيف RAR لمعاينة المخطط.")
                    input.use { source ->
                        FileOutputStream(partial).use { output ->
                            ParcelFileDescriptor.dup(output.fd).use { target ->
                                val result = NativeRarExtractor.extractPrefix(
                                    source.fd, target.fd, maxPrefixBytes
                                )
                                prefixBytes = result.sizeBytes
                                sha256 = result.sha256
                            }
                            output.fd.sync()
                        }
                    }
                }
                SqliteSourceFormat.SQLITE -> {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val input = contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("تعذر فتح قاعدة SQLite لمعاينة المخطط.")
                    input.use { source ->
                        FileOutputStream(partial).use { output ->
                            val buffer = ByteArray(minOf(COPY_BUFFER_BYTES.toLong(), maxPrefixBytes).toInt())
                            while (prefixBytes < maxPrefixBytes) {
                                val requested = minOf(buffer.size.toLong(), maxPrefixBytes - prefixBytes).toInt()
                                val count = source.read(buffer, 0, requested)
                                if (count < 0) break
                                if (count == 0) continue
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                prefixBytes += count.toLong()
                            }
                            output.fd.sync()
                        }
                    }
                    sha256 = digest.digest().joinToString("") { "%02x".format(it) }
                }
            }
            require(prefixBytes >= SQLITE_HEADER_BYTES) {
                "لم تُستخرج بادئة كافية لقراءة ترويسة SQLite."
            }
            val logicalSize = readSqliteLogicalSize(partial)
            require(logicalSize >= prefixBytes) {
                "حجم SQLite المعلن أصغر من البادئة المستخرجة؛ ترويسة قاعدة البيانات غير متسقة."
            }
            if (logicalSize > prefixBytes) {
                // ftruncate creates a sparse tail; SQLite reads only schema pages present in the prefix.
                java.io.RandomAccessFile(partial, "rw").use { sparse ->
                    sparse.setLength(logicalSize)
                    sparse.fd.sync()
                }
            }
            check(partial.isFile && partial.length() == logicalSize) {
                "تعذر تثبيت طول قاعدة البيانات المنطقي لمعاينة المخطط."
            }
            PrefixStagedSource(
                file = partial,
                originalUri = uri.toString(),
                prefixBytes = prefixBytes,
                logicalDatabaseSizeBytes = logicalSize,
                prefixSha256 = sha256
            )
        } catch (error: Throwable) {
            partial.delete()
            throw error
        }
    }

    private fun readSqliteLogicalSize(file: File): Long {
        val header = ByteArray(SQLITE_HEADER_BYTES.toInt())
        file.inputStream().use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) break
                if (count > 0) offset += count
            }
            require(offset == header.size) { "ترويسة SQLite غير مكتملة في البادئة." }
        }
        require(header.copyOfRange(0, SQLITE_MAGIC.size).contentEquals(SQLITE_MAGIC)) {
            "المعاينة المحدودة تتطلب قاعدة SQLite قياسية غير مشفرة."
        }
        // SQLite stores multi-byte database-header integers in big-endian order.
        fun readU32(offset: Int): Long =
            ((header[offset].toLong() and 0xffL) shl 24) or
                ((header[offset + 1].toLong() and 0xffL) shl 16) or
                ((header[offset + 2].toLong() and 0xffL) shl 8) or
                (header[offset + 3].toLong() and 0xffL)

        val rawPageSize = ((header[16].toInt() and 0xff) shl 8) or
            (header[17].toInt() and 0xff)
        val pageSize = if (rawPageSize == 1) 65_536L else rawPageSize.toLong()
        require(pageSize in 512L..65_536L && (pageSize and (pageSize - 1L)) == 0L) {
            "حجم صفحة SQLite في الترويسة غير صالح."
        }
        val changeCounter = readU32(24)
        val pageCount = readU32(28)
        val versionValidFor = readU32(92)
        require(changeCounter == versionValidFor) {
            "حقل عدد صفحات SQLite غير موثوق لأن change-counter لا يطابق version-valid-for."
        }
        require(pageCount > 0L && pageCount <= Long.MAX_VALUE / pageSize) {
            "عدد صفحات SQLite غير موجود أو يتجاوز مجال 64-bit."
        }
        return pageCount * pageSize
    }

    private fun isSeekableDescriptor(descriptor: ParcelFileDescriptor): Boolean = try {
        Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_CUR)
        true
    } catch (_: ErrnoException) {
        false
    }

    private fun rewindDescriptor(descriptor: ParcelFileDescriptor) {
        try {
            Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET)
        } catch (error: ErrnoException) {
            throw IllegalStateException("تعذر إعادة موضع ملف ZIP قبل إعادة المحاولة.", error)
        }
    }

    private fun isDeflate64Unsupported(error: Throwable): Boolean =
        generateSequence(error) { it.cause }
            .take(6)
            .any { cause ->
                val message = cause.message?.lowercase(java.util.Locale.ROOT).orEmpty()
                message.contains("deflate64") ||
                    message.contains("method 9") ||
                    (message.contains("compression method") && message.contains("9"))
            }

    private fun extractZipPrefixWithLibarchive(
        inputFd: Int,
        output: FileOutputStream,
        maxPrefixBytes: Long,
        streamable: Boolean = false
    ): NativeZipExtractor.ExtractionResult {
        var archive = 0L
        var opened = false
        var foundDatabase = false
        var extracted = 0L
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            archive = Archive.readNew()
            if (streamable) {
                Archive.readSupportFormatZipStreamable(archive)
                Archive.readOpenFd(archive, inputFd, COPY_BUFFER_BYTES.toLong())
            } else {
                Archive.readSupportFormatZipSeekable(archive)
                Archive.readOpenFileName(
                    archive,
                    "/proc/self/fd/$inputFd".toByteArray(Charsets.US_ASCII),
                    COPY_BUFFER_BYTES.toLong()
                )
            }
            opened = true
            val buffer = ByteBuffer.allocateDirect(minOf(COPY_BUFFER_BYTES.toLong(), maxPrefixBytes).toInt())
            while (true) {
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                val name = ArchiveEntry.pathnameUtf8(entry)
                    ?: throw IllegalArgumentException("يحتوي ZIP على اسم ملف غير صالح.")
                require(isSafeZipEntryName(name)) { "يحتوي ZIP على مسار غير آمن: $name" }
                if (!isArchiveDatabaseName(name)) {
                    Archive.readDataSkip(archive)
                    continue
                }
                require(!foundDatabase) { "يحتوي ZIP على أكثر من ملف قاعدة بيانات." }
                foundDatabase = true
                require(ArchiveEntry.filetype(entry) == ZIP_REGULAR_FILE_TYPE) {
                    "مدخل قاعدة البيانات داخل ZIP ليس ملفاً عادياً."
                }
                require(!ArchiveEntry.isEncrypted(entry)) {
                    "ملف قاعدة البيانات داخل ZIP مشفر أو يتطلب كلمة مرور."
                }
                while (extracted < maxPrefixBytes) {
                    buffer.clear()
                    buffer.limit(minOf(buffer.capacity().toLong(), maxPrefixBytes - extracted).toInt())
                    Archive.readData(archive, buffer)
                    val count = buffer.position()
                    if (count == 0) break
                    buffer.flip()
                    digest.update(buffer.asReadOnlyBuffer())
                    while (buffer.hasRemaining()) {
                        check(output.channel.write(buffer) > 0) {
                            "توقفت الكتابة أثناء استخراج بادئة ZIP."
                        }
                    }
                    extracted += count.toLong()
                }
                break // Do not consume or decompress the remainder of this database entry.
            }
            require(foundDatabase) {
                "لم يُعثر داخل أرشيف ZIP على ملف .db أو .sqlite أو .sqlite3."
            }
            require(extracted > 0L) { "مدخل قاعدة البيانات في ZIP فارغ." }
            return NativeZipExtractor.ExtractionResult(
                extracted,
                digest.digest().joinToString("") { "%02x".format(it) }
            )
        } finally {
            if (archive != 0L) {
                if (opened) {
                    try {
                        Archive.readClose(archive)
                    } catch (_: Exception) {
                        // Preserve the primary extraction result; freeing the archive follows.
                    }
                }
                try {
                    Archive.readFree(archive)
                } catch (_: Exception) {
                    // Archive cleanup is best-effort and must not mask extraction failures.
                }
            }
        }
    }

    /**
     * Identifies RAR4/RAR5 by the source signature before choosing the native UnRAR path.
     */
    suspend fun isRarArchive(uri: Uri): Boolean {
        val format = detectSourceFormat(uri)
        return format == SqliteSourceFormat.RAR4 || format == SqliteSourceFormat.RAR5
    }

    /**
     * libarchive handles ZIP Store/Deflate/LZMA/BZip2/Zstd/ZIP64. Method 9 is
     * decoded separately by InflateLib so it is never sent to the unsupported stable path.
     */
    private fun extractZipWithLibarchive(
        inputFd: Int,
        output: FileOutputStream,
        progress: NativeZipExtractor.ProgressListener,
        streamable: Boolean = false
    ): NativeZipExtractor.ExtractionResult {
        var archive = 0L
        var opened = false
        var foundDatabase = false
        val digest = MessageDigest.getInstance("SHA-256")
        val writtenBytes = AtomicLong(0L)
        val writerFailure = AtomicReference<Throwable?>(null)
        val availableBuffers = ArrayBlockingQueue<ByteBuffer>(2)
        val readyBuffers = ArrayBlockingQueue<ByteBuffer>(2)
        repeat(2) { availableBuffers.put(ByteBuffer.allocateDirect(8 * 1024 * 1024)) }
        val poison = ByteBuffer.allocateDirect(0)
        val writer = Thread({
            var nextProgress = 32L * 1024L * 1024L
            try {
                while (true) {
                    val buffer = readyBuffers.take()
                    if (buffer === poison) break
                    val blockBytes = buffer.remaining().toLong()
                    digest.update(buffer.asReadOnlyBuffer())
                    while (buffer.hasRemaining()) {
                        check(output.channel.write(buffer) > 0) {
                            "توقفت الكتابة أثناء استخراج ZIP."
                        }
                    }
                    val total = writtenBytes.addAndGet(blockBytes)
                    if (total >= nextProgress) {
                        progress.onProgress(total)
                        nextProgress = if (total > Long.MAX_VALUE - 32L * 1024L * 1024L) {
                            Long.MAX_VALUE
                        } else {
                            total + 32L * 1024L * 1024L
                        }
                    }
                    buffer.clear()
                    availableBuffers.put(buffer)
                }
            } catch (error: Throwable) {
                writerFailure.compareAndSet(null, error)
            }
        }, "daleel-zip-output-hash")
        var writerStarted = false

        fun checkWriter() {
            val failure = writerFailure.get() ?: return
            if (failure is CancellationException) throw failure
            throw IllegalStateException("فشل مسار الكتابة أو حساب بصمة ZIP.", failure)
        }

        fun takeOutputBuffer(): ByteBuffer {
            while (true) {
                checkWriter()
                val buffer = availableBuffers.poll(100L, TimeUnit.MILLISECONDS)
                if (buffer != null) return buffer
            }
        }

        fun enqueueOutput(buffer: ByteBuffer) {
            while (true) {
                checkWriter()
                if (readyBuffers.offer(buffer, 100L, TimeUnit.MILLISECONDS)) return
            }
        }

        try {
            writer.start()
            writerStarted = true
            archive = Archive.readNew()
            if (streamable) {
                Archive.readSupportFormatZipStreamable(archive)
                Archive.readOpenFd(archive, inputFd, COPY_BUFFER_BYTES.toLong())
            } else {
                Archive.readSupportFormatZipSeekable(archive)
                Archive.readOpenFileName(
                    archive,
                    "/proc/self/fd/$inputFd".toByteArray(Charsets.US_ASCII),
                    COPY_BUFFER_BYTES.toLong()
                )
            }
            opened = true

            while (true) {
                checkWriter()
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                val name = ArchiveEntry.pathnameUtf8(entry)
                    ?: throw IllegalArgumentException("يحتوي الأرشيف على اسم ملف غير صالح.")
                require(isSafeZipEntryName(name)) { "يحتوي الأرشيف على مسار غير آمن: $name" }
                if (!isArchiveDatabaseName(name)) {
                    Archive.readDataSkip(archive)
                    continue
                }
                require(!foundDatabase) { "يحتوي الأرشيف على أكثر من ملف قاعدة بيانات." }
                foundDatabase = true
                require(ArchiveEntry.filetype(entry) == ZIP_REGULAR_FILE_TYPE) {
                    "مدخل قاعدة البيانات ليس ملفاً عادياً؛ رُفض الرابط أو المجلد."
                }
                require(!ArchiveEntry.isEncrypted(entry)) {
                    "ملف قاعدة البيانات داخل ZIP مشفر أو يتطلب كلمة مرور."
                }
                while (true) {
                    checkWriter()
                    val buffer = takeOutputBuffer()
                    buffer.clear()
                    Archive.readData(archive, buffer)
                    val count = buffer.position()
                    if (count == 0) {
                        availableBuffers.put(buffer)
                        break
                    }
                    buffer.flip()
                    enqueueOutput(buffer)
                }
            }
            checkWriter()
        } finally {
            if (writerStarted) {
                if (writer.isAlive) {
                    while (!readyBuffers.offer(poison, 100L, TimeUnit.MILLISECONDS)) {
                        if (writerFailure.get() != null || !writer.isAlive) break
                    }
                }
                writer.join()
            }
            if (archive != 0L) {
                if (opened) {
                    try {
                        Archive.readClose(archive)
                    } catch (_: Exception) {
                        // Preserve the primary extraction result; freeing the archive follows.
                    }
                }
                try {
                    Archive.readFree(archive)
                } catch (_: Exception) {
                    // Archive cleanup is best-effort and must not mask extraction failures.
                }
            }
        }

        checkWriter()
        require(foundDatabase) { "لم يُعثر داخل أرشيف ZIP على ملف .db أو .sqlite أو .sqlite3." }
        val extracted = writtenBytes.get()
        require(extracted > 0L) { "مدخل قاعدة البيانات في ZIP فارغ." }
        progress.onProgress(extracted)
        return NativeZipExtractor.ExtractionResult(
            extracted,
            digest.digest().joinToString("") { "%02x".format(it) }
        )
    }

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
        val capabilityMask = NativeRarExtractor.formatCapabilities()
        require(if (detectedRar5) capabilityMask and 2 != 0 else capabilityMask and 1 != 0) {
            "محرك فك الضغط الأصلي لا يعلن دعم صيغة RAR المطلوبة."
        }

        val id = UUID.randomUUID().toString()
        val partial = File(directory, "$id.db.part")
        val completed = File(directory, "$id.db")
        var extracted = 0L
        var streamedSha256 = ""
        var nextSpaceCheckBytes = SPACE_CHECK_INTERVAL_BYTES
        val coroutineContext = currentCoroutineContext()
        try {
            val input = contentResolver.openFileDescriptor(uri, "r")
                ?: throw IllegalStateException("تعذر فتح ملف RAR المحدد.")
            input.use { sourceDescriptor ->
                FileOutputStream(partial).use { output ->
                    // Duplicate the output descriptor so JNI never owns or closes the Kotlin stream.
                    ParcelFileDescriptor.dup(output.fd).use { outputDescriptor ->
                        val extraction = NativeRarExtractor.extract(
                            sourceDescriptor.fd,
                            outputDescriptor.fd
                        ) { extractedBytes ->
                            coroutineContext.ensureActive()
                            require(extractedBytes >= extracted) {
                                "أبلغ محرك UnRAR عن تقدّم غير متزايد."
                            }
                            extracted = extractedBytes
                            if (extractedBytes >= nextSpaceCheckBytes) {
                                if (availableBytes(context, directory) < MIN_FREE_SPACE_AFTER_STAGING_BYTES) {
                                    throw IllegalStateException(
                                        "نفدت مساحة التخزين الآمنة أثناء استخراج RAR؛ أُوقف الاستخراج وحُذفت النسخة الجزئية."
                                    )
                                }
                                nextSpaceCheckBytes = nextStorageCheck(extractedBytes)
                            }
                            onProgress(extractedBytes)
                        }
                        extracted = extraction.sizeBytes
                        streamedSha256 = extraction.sha256
                    }
                    output.fd.sync()
                }
            }

            require(extracted >= MIN_SQLITE_FILE_BYTES) {
                "ملف قاعدة البيانات داخل أرشيف RAR أقصر من أن يكون صالحاً."
            }
            check(partial.isFile && partial.length() == extracted) {
                "حجم قاعدة البيانات المستخرجة من RAR لا يطابق عدد البايتات."
            }
            if (isPlaintextSqlite(partial)) {
                require(partial.length() >= SQLITE_HEADER_BYTES) {
                    "ترويسة SQLite في الملف المستخرج من RAR غير مكتملة."
                }
            }

            // SHA-256 was updated natively for each UCM_PROCESSDATA output chunk.
            // No second 26+ GiB disk read is performed after extraction.
            coroutineContext.ensureActive()
            check(partial.renameTo(completed)) {
                "تعذر تثبيت قاعدة البيانات المستخرجة من RAR في التخزين الداخلي."
            }
            check(completed.length() == extracted) {
                "حجم قاعدة البيانات المستخرجة من RAR لا يطابق عدد البايتات؛ أُلغيت عملية التسجيل."
            }
            check(streamedSha256.length == 64) {
                "لم يُرجع محرك UnRAR بصمة SHA-256 كاملة."
            }
            StagedSource(completed, uri.toString(), extracted, streamedSha256)
        } catch (error: Throwable) {
            partial.delete()
            completed.delete()
            when (error) {
                is CancellationException -> throw error
                is OutOfMemoryError -> throw IllegalStateException(
                    "تعذر إكمال استخراج RAR بسبب نفاد ذاكرة النظام؛ لم تُعتمد قاعدة بيانات جزئية.",
                    error
                )
                is IllegalArgumentException -> throw error
                is IllegalStateException -> throw error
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
        private const val RAR_PASSWORD_MESSAGE =
            "أرشيف RAR محمي بكلمة مرور. فك حماية الأرشيف ثم أعد اختياره؛ لا تُستخدم كلمة مرور SQLCipher لفك ضغط RAR."
        private val RAR4_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x00)
        private val RAR5_MAGIC = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00)
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val MIN_SCHEMA_PREFIX_BYTES = 1024L * 1024L
        private const val DEFAULT_SCHEMA_PREFIX_BYTES = 4L * 1024L * 1024L
        private const val MAX_SCHEMA_PREFIX_BYTES = 32L * 1024L * 1024L
        private const val ZIP_REGULAR_FILE_TYPE = 0x8000
        private const val SPACE_CHECK_INTERVAL_BYTES = 64L * 1024L * 1024L
        private const val MIN_SQLITE_FILE_BYTES = 16L
        private const val SQLITE_HEADER_BYTES = 100L
        private const val MIN_FREE_SPACE_AFTER_STAGING_BYTES = 64L * 1024L * 1024L
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
