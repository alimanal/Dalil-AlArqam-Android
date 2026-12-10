package com.example.domain.importer

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

/**
 * Durable non-secret metadata mapping a WorkManager UUID to its staged SQLite input.
 * Passwords are stored separately in SqliteImportSecretStore and never enter this journal.
 */
class SqliteImportTaskJournal(context: Context) {
    private val root = File(context.noBackupFilesDir, "sqlite-import-journal")
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class Entry(
        val workId: String,
        val filePath: String,
        val fileName: String,
        val fileUriHash: String,
        val contentHash: String,
        val secretId: String?,
        val createdAt: Long
    )

    fun put(
        workId: UUID,
        filePath: String,
        fileName: String,
        fileUriHash: String,
        contentHash: String,
        secretId: String?
    ) {
        check(root.exists() || root.mkdirs()) { "تعذر إنشاء سجل مهام الاستيراد" }
        val entry = Entry(
            workId = workId.toString(),
            filePath = filePath,
            fileName = fileName,
            fileUriHash = fileUriHash,
            contentHash = contentHash,
            secretId = secretId,
            createdAt = System.currentTimeMillis()
        )
        val bytes = json.encodeToString(entry).toByteArray(Charsets.UTF_8)
        val temporary = File(root, "${entry.workId}.part")
        val target = File(root, "${entry.workId}.json")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            check(temporary.renameTo(target)) { "تعذر حفظ سجل مهمة الاستيراد" }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    fun get(workId: UUID): Entry? {
        val file = File(root, "$workId.json")
        if (!file.isFile || file.length() !in 2L..MAX_ENTRY_BYTES) return null
        return runCatching {
            FileInputStream(file).bufferedReader(Charsets.UTF_8).use {
                json.decodeFromString<Entry>(it.readText())
            }.takeIf { it.workId == workId.toString() }
        }.getOrNull()
    }

    fun list(): List<Entry> {
        val files = root.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?: return emptyList()
        return files.mapNotNull { file ->
            runCatching {
                FileInputStream(file).bufferedReader(Charsets.UTF_8).use {
                    json.decodeFromString<Entry>(it.readText())
                }.also { entry ->
                    require(entry.workId == file.name.removeSuffix(".json"))
                }
            }.getOrNull()
        }
    }

    fun delete(workId: String) {
        val id = runCatching { UUID.fromString(workId) }.getOrNull() ?: return
        File(root, "$id.json").delete()
        File(root, "$id.part").delete()
    }

    companion object {
        private const val MAX_ENTRY_BYTES = 16_384L
    }
}
