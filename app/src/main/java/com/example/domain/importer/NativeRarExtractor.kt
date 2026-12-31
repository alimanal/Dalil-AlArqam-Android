package com.example.domain.importer


/**
 * 64-bit native RAR extraction bridge. The input is the original SAF descriptor;
 * output is a private staging descriptor. No archive bytes are materialized in the JVM heap.
 */
object NativeRarExtractor {
    fun interface ProgressListener {
        fun onProgress(extractedBytes: Long)
    }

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

    fun extract(inputFd: Int, outputFd: Int, listener: ProgressListener): Long {
        ensureAvailable()
        val extracted = nativeExtractSqlite(inputFd, outputFd, listener)
        return when {
            extracted >= 0L -> extracted
            extracted == -4L -> throw IllegalArgumentException(
                "يحتوي أرشيف RAR على مسار غير آمن أو ملف قاعدة بيانات ليس ملفاً عادياً."
            )
            extracted == -5L -> throw IllegalArgumentException(
                "تعذر فك الملف داخل أرشيف RAR؛ قد يكون مشفراً بكلمة مرور أو يستخدم طريقة ضغط غير مدعومة."
            )
            extracted == -6L -> throw IllegalStateException("أُوقفت عملية استخراج RAR.")
            extracted == -8L -> throw IllegalStateException("تعذرت الكتابة إلى مساحة التخزين أثناء استخراج RAR.")
            extracted == -9L -> throw IllegalArgumentException(
                "لم يُعثر داخل أرشيف RAR على ملف .db أو .sqlite أو .sqlite3."
            )
            extracted == -10L -> throw OutOfMemoryError(
                "نفدت الذاكرة الأصلية أثناء فك RAR؛ أُلغيت العملية قبل اعتماد قاعدة جزئية."
            )
            extracted == -11L -> throw IllegalStateException(
                "توقف محرك فك ضغط RAR بسبب استثناء أصلي غير متوقع."
            )
            else -> throw IllegalArgumentException(
                "تعذر قراءة أرشيف RAR4/RAR5 (رمز المحرك: $extracted)."
            )
        }
    }

    private external fun nativeExtractSqlite(
        inputFd: Int,
        outputFd: Int,
        listener: ProgressListener
    ): Long

    private external fun nativeRarFormatCapabilities(): Int
    private external fun nativeArchiveSizeWidthBits(): Int
}
