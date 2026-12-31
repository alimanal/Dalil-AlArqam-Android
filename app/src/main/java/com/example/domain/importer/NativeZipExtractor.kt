package com.example.domain.importer

import java.util.concurrent.CancellationException

/** Native ZIP bridge: libarchive handles standard ZIP methods/ZIP64; InflateLib handles method 9. */
object NativeZipExtractor {
    const val DEFLATE64_METHOD = 9
    fun interface ProgressListener { fun onProgress(extractedBytes: Long) }
    data class ExtractionResult(val sizeBytes: Long, val sha256: String)
    private val libraryLoaded = runCatching { System.loadLibrary("rar_native"); true }.getOrDefault(false)

    fun isNativeAvailable(): Boolean = libraryLoaded

    fun ensureAvailable() { check(isNativeAvailable()) { "محرك ZIP الأصلي غير متاح على هذه البنية." } }
    fun archiveSizeWidthBits(): Int { ensureAvailable(); return nativeArchiveSizeWidthBits() }
    fun databaseCompressionMethod(inputFd: Int): Int {
        ensureAvailable()
        val method = nativeZipDatabaseCompressionMethod(inputFd)
        if (method < 0) throw archiveError(method.toLong())
        return method
    }
    fun firstRegularEntryCompressionMethodForTest(inputFd: Int): Int {
        ensureAvailable()
        val method = nativeZipFirstRegularEntryCompressionMethod(inputFd)
        if (method < 0) throw archiveError(method.toLong())
        return method
    }
    fun extractDatabaseDeflate64(inputFd: Int, outputFd: Int, listener: ProgressListener) =
        extract(inputFd, outputFd, listener, true)
    fun extractFirstFileForTest(
        inputFd: Int, outputFd: Int, listener: ProgressListener = ProgressListener { }
    ) = extract(inputFd, outputFd, listener, false)
    private fun extract(inputFd: Int, outputFd: Int, listener: ProgressListener, databaseOnly: Boolean): ExtractionResult {
        ensureAvailable()
        val digest = ByteArray(32)
        val size = nativeExtractDeflate64(inputFd, outputFd, listener, databaseOnly, digest)
        if (size < 0L) throw archiveError(size)
        return ExtractionResult(size, digest.joinToString("") {
            (it.toInt() and 0xff).toString(16).padStart(2, '0')
        })
    }
    private fun archiveError(code: Long): RuntimeException = when (code) {
        -2L -> IllegalStateException("موفر SAF لم يوفّر واصف ZIP قابلاً للبحث العشوائي.")
        -3L -> IllegalArgumentException("ترويسة ZIP أو الدليل المركزي/ZIP64 تالف أو غير صالح.")
        -4L -> IllegalArgumentException("مسار ZIP غير آمن أو مدخل قاعدة البيانات ليس ملفاً عادياً.")
        -5L -> IllegalArgumentException("ملف قاعدة البيانات داخل ZIP مشفر أو متعدد التشفير.")
        -6L -> IllegalArgumentException("فشل فك Deflate64 أو تحقق الحجم/CRC؛ الأرشيف تالف أو مبتور.")
        -7L -> IllegalStateException("تعذرت الكتابة إلى ملف ZIP المرحلي.")
        -8L -> IllegalArgumentException("حجم مدخل ZIP يتجاوز حدود 64-bit الآمنة.")
        -9L -> IllegalArgumentException("لم يُعثر على مدخل الملف المطلوب داخل ZIP.")
        -10L -> OutOfMemoryError("نفدت الذاكرة الأصلية أثناء فك Deflate64.")
        -11L -> IllegalStateException("حدث استثناء أصلي غير متوقع أثناء فك Deflate64.")
        -12L -> IllegalArgumentException("يحتوي ZIP على أكثر من ملف قاعدة بيانات.")
        -13L -> CancellationException("أُوقفت عملية فك ZIP بواسطة متابعة التقدم أو فحص التخزين.")
        -14L -> IllegalArgumentException("المدخل المحدد ليس Deflate64 (Method 9).")
        else -> IllegalArgumentException("تعذر فك ZIP عبر المحرك الأصلي (الرمز: $code).")
    }
    private external fun nativeZipDatabaseCompressionMethod(inputFd: Int): Int
    private external fun nativeZipFirstRegularEntryCompressionMethod(inputFd: Int): Int
    private external fun nativeExtractDeflate64(
        inputFd: Int, outputFd: Int, listener: ProgressListener,
        databaseOnly: Boolean, digestOutput: ByteArray
    ): Long
    private external fun nativeArchiveSizeWidthBits(): Int
}
