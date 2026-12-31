package com.example.domain.importer

import java.util.concurrent.CancellationException

/**
 * JNI bridge to the pinned official RARLAB UnRAR source.
 *
 * UnRAR emits decompressed chunks through UCM_PROCESSDATA. The callback writes
 * them directly to the app-owned staging descriptor and updates SHA-256 without
 * creating an archive-named file or materializing the expanded database in memory.
 */
object NativeRarExtractor {
    fun interface ProgressListener {
        fun onProgress(extractedBytes: Long)
    }

    data class ExtractionResult(
        val sizeBytes: Long,
        val sha256: String
    )

    private val libraryLoaded: Boolean = runCatching {
        System.loadLibrary("rar_native")
        true
    }.getOrDefault(false)

    fun isAvailable(): Boolean = libraryLoaded

    fun ensureAvailable() {
        check(libraryLoaded) {
            "محرك فك ضغط RAR الأصلي غير متاح على هذا الجهاز أو لهذه البنية."
        }
    }

    fun formatCapabilities(): Int {
        ensureAvailable()
        return nativeRarFormatCapabilities()
    }

    fun archiveSizeWidthBits(): Int {
        ensureAvailable()
        return nativeArchiveSizeWidthBits()
    }

    fun extract(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener
    ): ExtractionResult = extractInternal(inputFd, outputFd, listener, databaseOnly = true)

    internal fun extractFirstFileForTest(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener = ProgressListener { }
    ): ExtractionResult = extractInternal(inputFd, outputFd, listener, databaseOnly = false)

    private fun extractInternal(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener,
        databaseOnly: Boolean
    ): ExtractionResult {
        ensureAvailable()
        val digest = ByteArray(32)
        val extracted = nativeExtractSqlite(inputFd, outputFd, listener, databaseOnly, digest)
        if (extracted < 0L) throw extractionError(extracted)
        return ExtractionResult(
            sizeBytes = extracted,
            sha256 = digest.joinToString("") {
                (it.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        )
    }

    fun extractPrefix(
        inputFd: Int,
        outputFd: Int,
        maxOutputBytes: Long
    ): ExtractionResult {
        require(maxOutputBytes > 0L) { "حجم بادئة RAR المطلوبة غير صالح." }
        ensureAvailable()
        val digest = ByteArray(32)
        val extracted = nativeExtractSqlitePrefix(inputFd, outputFd, digest, maxOutputBytes)
        if (extracted < 0L) throw extractionError(extracted)
        return ExtractionResult(
            sizeBytes = extracted,
            sha256 = digest.joinToString("") {
                (it.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        )
    }

    private fun extractionError(extracted: Long): Throwable = when (extracted) {
        -4L -> IllegalArgumentException("يحتوي أرشيف RAR على مسار غير آمن أو رابط/ملف قاعدة بيانات غير عادي.")
        -5L -> IllegalArgumentException("أرشيف RAR مشفر بكلمة مرور أو يتطلب كلمة مرور غير متاحة.")
        -6L -> CancellationException("أُوقفت عملية استخراج RAR.")
        -7L -> IllegalArgumentException("حجم الملف المستخرج تجاوز حدود 64-bit الآمنة.")
        -8L -> IllegalStateException("تعذرت الكتابة إلى مساحة التخزين أثناء استخراج RAR.")
        -9L -> IllegalArgumentException("لم يُعثر داخل أرشيف RAR على ملف .db أو .sqlite أو .sqlite3.")
        -10L -> OutOfMemoryError("نفدت الذاكرة الأصلية أثناء فك RAR؛ أُلغيت العملية قبل اعتماد قاعدة جزئية.")
        -11L -> IllegalStateException("توقف محرك UnRAR بسبب استثناء أصلي غير متوقع.")
        -12L -> IllegalArgumentException("قاعدة البيانات موزعة على أجزاء RAR متعددة؛ يلزم توفير جميع الأجزاء.")
        -13L -> IllegalStateException("أُوقف الاستخراج بواسطة فحص المساحة أو متابعة التقدم؛ حُذفت النسخة الجزئية.")
        -14L -> IllegalArgumentException("فشل تحقق CRC لبيانات RAR؛ قد يكون الأرشيف تالفاً أو غير مكتمل.")
        else -> IllegalArgumentException("تعذر قراءة أرشيف RAR4/RAR5 عبر UnRAR (رمز المحرك: $extracted).")
    }

    private external fun nativeExtractSqlite(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener,
        databaseOnly: Boolean,
        digestOutput: ByteArray
    ): Long

    private external fun nativeExtractSqlitePrefix(
        inputFd: Int,
        outputFd: Int,
        digestOutput: ByteArray,
        maxOutputBytes: Long
    ): Long

    private external fun nativeRarFormatCapabilities(): Int
    private external fun nativeArchiveSizeWidthBits(): Int
}
