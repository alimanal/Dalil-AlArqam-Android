package com.example.domain.importer

import java.util.concurrent.CancellationException

/** Native ZIP bridge: three-stage streaming for Stored, Deflate and Deflate64; libarchive handles other ZIP methods. */
object NativeZipExtractor {
    const val DEFLATE64_METHOD = 9
    fun interface ProgressListener { fun onProgress(extractedBytes: Long) }
    data class ExtractionResult(val sizeBytes: Long, val sha256: String)
    private val libraryLoaded = runCatching { System.loadLibrary("rar_native"); true }.getOrDefault(false)

    fun isNativeAvailable(): Boolean = libraryLoaded

    fun ensureAvailable() { check(isNativeAvailable()) { "محرك ZIP الأصلي غير متاح على هذه البنية." } }
    fun archiveSizeWidthBits(): Int { ensureAvailable(); return nativeArchiveSizeWidthBits() }
    fun centralDirectoryDatabaseCompressionMethodForTest(inputFd: Int): Int {
        ensureAvailable()
        return nativeZipDatabaseCentralDirectoryCompressionMethodForTest(inputFd)
    }

    /**
     * Returns the method only when a valid central directory was parsed.
     * A missing/invalid EOCD intentionally yields null so libarchive can retain
     * compatibility with local-header-readable ZIP streams that have trailing data.
     */
    fun databaseCompressionMethodFromCentralDirectory(inputFd: Int): Int? {
        ensureAvailable()
        return nativeZipDatabaseCentralDirectoryCompressionMethodForTest(inputFd)
            .takeIf { it >= 0 }
    }

    fun databaseCompressionMethod(inputFd: Int): Int {
        ensureAvailable()
        val method = nativeZipDatabaseCompressionMethod(inputFd)
        if (method < 0) throw archiveError(method.toLong())
        return method
    }

    fun databaseUncompressedSizeBytes(inputFd: Int): Long {
        ensureAvailable()
        val size = nativeZipDatabaseUncompressedSize(inputFd)
        if (size < 0L) throw archiveError(size)
        return size
    }

    fun reserveOutput(outputFd: Int, expectedBytes: Long) {
        require(expectedBytes >= 0L) { "حجم الحجز المسبق لملف ZIP غير صالح." }
        ensureAvailable()
        val status = nativeZipReserveOutput(outputFd, expectedBytes)
        if (status < 0) throw archiveError(status.toLong())
    }
    fun firstRegularEntryCompressionMethodForTest(inputFd: Int): Int {
        ensureAvailable()
        val method = nativeZipFirstRegularEntryCompressionMethod(inputFd)
        if (method < 0) throw archiveError(method.toLong())
        return method
    }
    fun extractDatabaseParallel(inputFd: Int, outputFd: Int, listener: ProgressListener) =
        extract(inputFd, outputFd, listener, true)

    fun extractDatabaseDeflate64(inputFd: Int, outputFd: Int, listener: ProgressListener) =
        extractDatabaseParallel(inputFd, outputFd, listener)

    fun extractDatabaseDeflate64Prefix(
        inputFd: Int,
        outputFd: Int,
        maxOutputBytes: Long
    ): ExtractionResult {
        require(maxOutputBytes > 0L) { "حجم بادئة ZIP المطلوب غير صالح." }
        return extract(inputFd, outputFd, ProgressListener { }, true, maxOutputBytes)
    }
    fun extractFirstFileForTest(
        inputFd: Int, outputFd: Int, listener: ProgressListener = ProgressListener { }
    ) = extract(inputFd, outputFd, listener, false)
    private fun extract(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener,
        databaseOnly: Boolean,
        maxOutputBytes: Long = 0L
    ): ExtractionResult {
        ensureAvailable()
        val digest = ByteArray(32)
        val size = nativeExtractParallel(inputFd, outputFd, listener, databaseOnly, digest, maxOutputBytes)
        if (size < 0L) throw archiveError(size)
        return ExtractionResult(size, digest.joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        })
    }
    private fun archiveError(code: Long): Throwable = when (code) {
        -2L -> IllegalStateException("فشل الوصول العشوائي إلى ملف ZIP عبر SAF [ZIP-RSN-SAF-PREAD-FAILED/-2].")
        -3L -> IllegalArgumentException("فشل تحقق بنية ZIP دون سبب فرعي معروف [ZIP-RSN-LEGACY-STRUCTURE/-3].")
        -30L -> IllegalArgumentException("حجم ملف ZIP أصغر من ترويسة EOCD [ZIP-RSN-FILE-TOO-SMALL/-30].")
        -31L -> IllegalArgumentException("لم يُعثر على EOCD صالح في نافذة نهاية ZIP [ZIP-RSN-EOCD-NOT-FOUND/-31].")
        -32L -> IllegalArgumentException("حقول القرص في EOCD غير مدعومة أو غير متسقة [ZIP-RSN-MULTI-DISK-EOCD/-32].")
        -33L -> IllegalArgumentException("Locator الخاص بـ ZIP64 مفقود أو غير صالح [ZIP-RSN-ZIP64-LOCATOR-INVALID/-33].")
        -34L -> IllegalArgumentException("سجل ZIP64 EOCD غير صالح أو خارج حدود الملف [ZIP-RSN-ZIP64-EOCD-INVALID/-34].")
        -35L -> IllegalArgumentException("عدد إدخالات ZIP64 غير متسق بين القرص والأرشيف [ZIP-RSN-ZIP64-DISK-COUNT-MISMATCH/-35].")
        -36L -> IllegalArgumentException("عدد الإدخالات أو نطاق الدليل المركزي يتجاوز حدود ZIP [ZIP-RSN-CENTRAL-DIRECTORY-RANGE/-36].")
        -37L -> IllegalArgumentException("توقيع أو طول سجل الدليل المركزي غير صالح [ZIP-RSN-CENTRAL-ENTRY-HEADER/-37].")
        -38L -> IllegalArgumentException("أطوال الاسم أو Extra Field أو التعليق تتجاوز سجل الدليل المركزي [ZIP-RSN-CENTRAL-ENTRY-LENGTH/-38].")
        -39L -> IllegalArgumentException("بنية Extra Field في الدليل المركزي غير صالحة [ZIP-RSN-EXTRA-FIELD-MALFORMED/-39].")
        -40L -> IllegalArgumentException("حقول ZIP64 Extended Information ناقصة أو مبتورة [ZIP-RSN-ZIP64-EXTRA-INCOMPLETE/-40].")
        -41L -> IllegalArgumentException("مدخل قاعدة البيانات يشير إلى قرص ZIP آخر [ZIP-RSN-ENTRY-ON-OTHER-DISK/-41].")
        -42L -> IllegalArgumentException("ترويسة Local File Header غير صالحة أو طريقة الضغط لا تطابق الدليل المركزي [ZIP-RSN-LOCAL-HEADER-INVALID/-42].")
        -43L -> IllegalArgumentException("أعلام Local Header لا تتطابق مع Central Directory [ZIP-RSN-LOCAL-FLAGS-MISMATCH/-43].")
        -44L -> IllegalArgumentException("إزاحة البيانات المضغوطة أو نطاقها خارج الملف [ZIP-RSN-COMPRESSED-DATA-RANGE/-44].")
        -45L -> IllegalArgumentException("اسم Local Header يختلف عن اسم Central Directory [ZIP-RSN-LOCAL-NAME-MISMATCH/-45].")
        -4L -> IllegalArgumentException("مسار ZIP غير آمن أو مدخل قاعدة البيانات ليس ملفاً عادياً.")
        -5L -> IllegalArgumentException("ملف قاعدة البيانات داخل ZIP مشفر أو متعدد التشفير.")
        -6L -> IllegalArgumentException("فشل فك ZIP أو تحقق الحجم/CRC؛ الأرشيف تالف أو مبتور.")
        -7L -> IllegalStateException("تعذرت الكتابة إلى ملف ZIP المرحلي.")
        -8L -> IllegalArgumentException("حجم مدخل ZIP يتجاوز حدود 64-bit الآمنة.")
        -9L -> IllegalArgumentException("لم يُعثر على مدخل الملف المطلوب داخل ZIP.")
        -10L -> OutOfMemoryError("نفدت الذاكرة الأصلية أثناء فك ZIP.")
        -11L -> IllegalStateException("حدث استثناء أصلي غير متوقع أثناء فك Deflate64.")
        -12L -> IllegalArgumentException("يحتوي ZIP على أكثر من ملف قاعدة بيانات.")
        -13L -> CancellationException("أُوقفت عملية فك ZIP بواسطة متابعة التقدم أو فحص التخزين.")
        -14L -> IllegalArgumentException("طريقة ضغط ZIP غير مدعومة في المحرك الأصلي.")
        -15L -> IllegalStateException("فشل تحديث التقدم أو فحص مساحة التخزين أثناء فك ZIP.")
        else -> IllegalArgumentException("تعذر فك ZIP عبر المحرك الأصلي (الرمز: $code).")
    }
    private external fun nativeZipDatabaseCentralDirectoryCompressionMethodForTest(inputFd: Int): Int
    private external fun nativeZipDatabaseCompressionMethod(inputFd: Int): Int
    private external fun nativeZipFirstRegularEntryCompressionMethod(inputFd: Int): Int
    private external fun nativeZipDatabaseUncompressedSize(inputFd: Int): Long
    private external fun nativeZipReserveOutput(outputFd: Int, expectedBytes: Long): Int
    private external fun nativeExtractParallel(
        inputFd: Int, outputFd: Int, listener: ProgressListener,
        databaseOnly: Boolean, digestOutput: ByteArray, maxOutputBytes: Long
    ): Long
    private external fun nativeArchiveSizeWidthBits(): Int
}
