package com.example.domain.sms

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SmsSheetImportMapping(
    val sheetName: String,
    val senderColumn: Int? = null,
    val receiverColumn: Int? = null,
    val bodyColumn: Int,
    val dateColumn: Int,
    val timeColumn: Int? = null,
    val peerPhoneColumn: Int? = null,
    val directionColumn: Int? = null,
    val peerNameColumn: Int? = null,
    val ownerPhone: String? = null,
    val ownerName: String? = null,
    val hasHeaderRow: Boolean = false,
    val headerRowNumber: Long = 1L,
    val receivedTimestampColumn: Int? = null,
    val sentTimestampColumn: Int? = null,
    val ownerPhoneRequired: Boolean = false,
    val messageIdColumn: Int? = null,
    val serviceCenterColumn: Int? = null,
    val senderNameColumn: Int? = null,
    val receiverNameColumn: Int? = null
) {
    fun toDomain(): SmsColumnMapping = SmsColumnMapping(
        senderColumn = senderColumn,
        receiverColumn = receiverColumn,
        senderNameColumn = senderNameColumn,
        receiverNameColumn = receiverNameColumn,
        bodyColumn = bodyColumn,
        dateColumn = dateColumn,
        timeColumn = timeColumn,
        peerPhoneColumn = peerPhoneColumn,
        directionColumn = directionColumn,
        peerNameColumn = peerNameColumn,
        ownerPhone = ownerPhone,
        ownerName = ownerName,
        receivedTimestampColumn = receivedTimestampColumn,
        sentTimestampColumn = sentTimestampColumn,
        ownerPhoneRequired = ownerPhoneRequired,
        messageIdColumn = messageIdColumn,
        serviceCenterColumn = serviceCenterColumn
    )
}

@Serializable
data class SmsArchiveImportTask(
    val taskId: String,
    val archiveId: Long,
    val fileName: String,
    val stagedFilePath: String,
    val contentHash: String,
    val mappingsJson: String,
    val excludeKnownCarriers: Boolean = true,
    val excludeAdvertisements: Boolean = true,
    val excludeMissedCallNotifications: Boolean = true,
    val allowedSenders: List<String> = emptyList(),
    val allowedPhrases: List<String> = emptyList(),
    val sourceFileId: Long? = null,
    val batchId: String? = null,
    val batchIndex: Int = 1,
    val batchCount: Int = 1
)

/** Persists larger import metadata outside WorkManager Data, whose serialized payload is limited. */
class SmsArchiveImportTaskJournal(context: Context) {
    private val directory = File(context.filesDir, "sms-archive-import-journal").apply { mkdirs() }
    private val json = Json { ignoreUnknownKeys = true }

    fun save(task: SmsArchiveImportTask) {
        require(task.taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) { "معرّف مهمة الاستيراد غير صالح." }
        val atomic = AtomicFile(File(directory, "${task.taskId}.json"))
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(json.encodeToString(task).toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            if (stream != null) atomic.failWrite(stream)
            throw error
        }
    }

    fun get(taskId: String): SmsArchiveImportTask? {
        if (!taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return null
        val file = File(directory, "${taskId}.json")
        if (!file.isFile) return null
        return runCatching {
            val atomic = AtomicFile(file)
            atomic.openRead().use { input ->
                json.decodeFromString<SmsArchiveImportTask>(input.readBytes().toString(Charsets.UTF_8))
            }
        }.getOrNull()
    }

    fun getAllTasks(): List<SmsArchiveImportTask> =
        directory.listFiles { file -> file.isFile && file.extension.equals("json", ignoreCase = true) }
            ?.mapNotNull { get(it.nameWithoutExtension) }
            .orEmpty()

    fun getBatch(batchId: String): List<SmsArchiveImportTask> =
        getAllTasks()
            .filter { it.batchId == batchId }
            .sortedBy { it.batchIndex }

    fun delete(taskId: String) {
        if (!taskId.matches(Regex("[A-Za-z0-9-]{1,80}"))) return
        AtomicFile(File(directory, "${taskId}.json")).delete()
    }
}
