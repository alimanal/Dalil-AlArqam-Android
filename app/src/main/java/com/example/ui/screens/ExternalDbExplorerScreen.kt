package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.db.entity.ExternalSqliteSourceEntity
import com.example.domain.importer.ExternalSqliteExplorerRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ExternalDbExplorerScreen(sources: List<ExternalSqliteSourceEntity>) {
    var selectedSource by remember { mutableStateOf<ExternalSqliteSourceEntity?>(null) }
    var schema by remember { mutableStateOf<ExternalSqliteExplorerRepository.Schema?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var searchText by remember { mutableStateOf("") }
    var selectedTable by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<ExternalSqliteExplorerRepository.TablePage?>(null) }
    var searchHits by remember { mutableStateOf<List<ExternalSqliteExplorerRepository.SearchHit>>(emptyList()) }
    var details by remember { mutableStateOf<ExternalSqliteExplorerRepository.RecordDetails?>(null) }
    var searchMode by remember { mutableStateOf(ExternalSqliteExplorerRepository.SearchMode.ALL) }
    var searchModeMenuExpanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun runTask(task: suspend () -> Unit) {
        scope.launch {
            busy = true
            error = null
            try {
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "تعذر تنفيذ طلب المستعرض."
            } finally {
                busy = false
            }
        }
    }

    fun openSource(source: ExternalSqliteSourceEntity) {
        selectedSource = source
        schema = null
        selectedTable = null
        page = null
        searchHits = emptyList()
        details = null
        runTask {
            schema = ExternalSqliteExplorerRepository.inspect(source, passphrase.takeIf { source.encrypted })
        }
    }

    LaunchedEffect(searchText, selectedSource, schema, passphrase, searchMode) {
        val source = selectedSource
        val currentSchema = schema
        val query = searchText.trim()
        if (source == null || currentSchema == null || query.isEmpty()) {
            searchHits = emptyList()
        } else {
            // Debounced live lookup keeps typing responsive while all SQL executes off the UI thread.
            delay(250L)
            try {
                searchHits = ExternalSqliteExplorerRepository.searchIndexed(
                    source,
                    currentSchema,
                    query,
                    passphrase.takeIf { source.encrypted },
                    mode = searchMode
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "تعذر البحث في قاعدة البيانات الخارجية."
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "مستعرض القواعد الخارجية والجداول المرتبطة",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            "قراءة فقط من الملف الخارجي الأصلي؛ لا تُنسخ السجلات إلى قاعدة التطبيق.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (selectedSource == null) {
            Text("اختر قاعدة مسجلة لعرض مخططها وجداولها:")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sources.isEmpty()) {
                    item {
                        Text(
                            "لا توجد قواعد خارجية مسجلة حتى الآن. أضف قاعدة SQLite من شاشة ربط قاعدة البيانات أولاً.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                items(sources, key = { it.id }) { source ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(source.displayName, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${source.fileSizeBytes / (1024L * 1024L)} MB • " +
                                    if (source.encrypted) "SQLCipher" else "SQLite",
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (source.encrypted) {
                                OutlinedTextField(
                                    value = passphrase,
                                    onValueChange = { passphrase = it },
                                    label = { Text("كلمة مرور القاعدة") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                            }
                            Button(onClick = { openSource(source) }) { Text("فتح المستعرض") }
                        }
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    selectedSource = null
                    schema = null
                    selectedTable = null
                    page = null
                    details = null
                    searchHits = emptyList()
                }) { Text("اختيار قاعدة أخرى") }
                Spacer(Modifier.weight(1f))
                Text(selectedSource?.displayName.orEmpty(), fontWeight = FontWeight.SemiBold)
            }
            if (busy) CircularProgressIndicator()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            val currentSchema = schema
            val source = selectedSource
            if (currentSchema != null && source != null) {
                OutlinedButton(
                    onClick = {
                        runTask {
                            schema = ExternalSqliteExplorerRepository.inspect(
                                source, passphrase.takeIf { source.encrypted }
                            )
                            selectedTable = null
                            page = null
                            details = null
                            searchHits = emptyList()
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("اكتشاف وربط جميع الجداول والعلاقات تلقائياً") }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { searchModeMenuExpanded = true }) {
                        Text("نطاق البحث: ${searchMode.title}")
                    }
                    DropdownMenu(
                        expanded = searchModeMenuExpanded,
                        onDismissRequest = { searchModeMenuExpanded = false }
                    ) {
                        ExternalSqliteExplorerRepository.SearchMode.values().forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.title) },
                                onClick = {
                                    searchMode = mode
                                    searchModeMenuExpanded = false
                                }
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        "${currentSchema.tables.size} جداول • ${currentSchema.relationships.size} روابط",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("بحث في الفهارس الأصلية حسب النطاق المختار") },
                    singleLine = true
                )
                Button(
                    onClick = {
                        runTask {
                            searchHits = ExternalSqliteExplorerRepository.searchIndexed(
                                source, currentSchema, searchText,
                                passphrase.takeIf { source.encrypted }, mode = searchMode
                            )
                        }
                    },
                    enabled = !busy && searchText.isNotBlank()
                ) { Text("بحث سريع") }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        Text(
                            "الجداول: ${currentSchema.tables.size} • العلاقات: ${currentSchema.relationships.size}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (selectedTable == null) {
                        items(currentSchema.tables, key = { it.name }) { table ->
                            Card(Modifier.fillMaxWidth().then(
                                if (table.hasRowId) Modifier.clickable {
                                    selectedTable = table.name
                                    page = null
                                    details = null
                                    runTask {
                                        page = ExternalSqliteExplorerRepository.firstPage(
                                            source, table.name, passphrase.takeIf { source.encrypted }
                                        )
                                    }
                                } else Modifier
                            )) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(table.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "عدد الصفوف التقديري: ${table.estimatedRows?.toString() ?: "غير متاح"} • " +
                                            "${table.columns.size} أعمدة • ${table.indexedColumns.size} أعمدة مفهرسة",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        table.columns.joinToString { it.name },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (!table.hasRowId) {
                                        Text(
                                            "هذا الجدول WITHOUT ROWID؛ تصفح الصفحات المتتابعة غير متاح له.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                    currentSchema.relationships.filter {
                                        it.childTable == table.name || it.parentTable == table.name
                                    }.forEach { relation ->
                                        Text(
                                            "${relation.childTable}.${relation.childColumn} ↔ " +
                                                "${relation.parentTable}.${relation.parentColumn}" +
                                                if (relation.inferred) " • مستنتج" else " • FK",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { selectedTable = null; page = null }) {
                                    Text("قائمة الجداول")
                                }
                                Text(selectedTable.orEmpty(), fontWeight = FontWeight.Bold)
                            }
                        }
                        val currentPage = page
                        currentPage?.rows?.let { rows ->
                            items(rows, key = { "${it.table}-${it.rowId}" }) { record ->
                                Card(Modifier.fillMaxWidth().clickable {
                                    runTask {
                                        details = ExternalSqliteExplorerRepository.details(
                                            source, currentSchema, record.table, record.rowId,
                                            passphrase.takeIf { source.encrypted }
                                        )
                                    }
                                }) {
                                    Column(Modifier.padding(10.dp)) {
                                        Text("ROWID: ${record.rowId}", fontWeight = FontWeight.SemiBold)
                                        record.fields.take(3).forEach { (key, value) ->
                                            Text("$key: ${value.orEmpty()}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text("عرض السجل والارتباطات", color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        if (currentPage?.hasMore == true && currentPage.nextRowId != null) {
                            item {
                                Button(onClick = {
                                    runTask {
                                        val next = ExternalSqliteExplorerRepository.nextPage(
                                            source, selectedTable!!, currentPage.nextRowId,
                                            passphrase.takeIf { source.encrypted }
                                        )
                                        page = currentPage.copy(
                                            rows = currentPage.rows + next.rows,
                                            nextRowId = next.nextRowId,
                                            hasMore = next.hasMore
                                        )
                                    }
                                }, enabled = !busy) { Text("تحميل 100 سجل إضافي") }
                            }
                        }
                        details?.let { recordDetails ->
                            item {
                                Card(Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("تفاصيل السجل • ${recordDetails.record.table}", fontWeight = FontWeight.Bold)
                                        recordDetails.record.fields.forEach { (key, value) ->
                                            Text("$key: ${value ?: "—"}", style = MaterialTheme.typography.bodySmall)
                                        }
                                        recordDetails.related.forEach { section ->
                                            Text(section.title, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                            section.records.forEach { related ->
                                                Text(
                                                    "ROWID ${related.rowId}: " +
                                                        related.fields.take(4).joinToString { "${it.first}=${it.second.orEmpty()}" },
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (searchHits.isNotEmpty()) {
                        item { Text("نتائج البحث المفهرس", fontWeight = FontWeight.Bold) }
                        items(searchHits, key = { "${it.table}-${it.rowId}-${it.column}" }) { hit ->
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    selectedTable = hit.table
                                    runTask {
                                        details = ExternalSqliteExplorerRepository.details(
                                            source, currentSchema, hit.table, hit.rowId,
                                            passphrase.takeIf { source.encrypted }
                                        )
                                    }
                                }
                            ) { Text("${hit.table} • ${hit.column}: ${hit.value.orEmpty()} • ROWID ${hit.rowId}") }
                        }
                    }
                }
            }
        }
    }
}
