package com.example.domain.importer

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import java.io.File

/**
 * Reports storage bytes Android can make available for app writes.
 *
 * API 26+ includes cache data the system may clear to satisfy allocation requests.
 * Tests and callers without an application context retain the File fallback.
 */
internal object StorageSpace {
    @SuppressLint("UsableSpace")
    fun availableBytes(context: Context?, directory: File): Long {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && context != null) {
            val storageManager = context.getSystemService(StorageManager::class.java)
            if (storageManager != null) {
                val allocatableBytes = runCatching {
                    val storageUuid = storageManager.getUuidForPath(directory)
                    storageManager.getAllocatableBytes(storageUuid)
                }.getOrNull()
                if (allocatableBytes != null && allocatableBytes >= 0L) {
                    return allocatableBytes
                }
            }
        }
        // Fallback for API < 26, unavailable UUIDs, and StorageManager failures.
        return directory.usableSpace
    }
}
