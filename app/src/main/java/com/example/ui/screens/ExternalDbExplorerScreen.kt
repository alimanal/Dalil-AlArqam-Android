package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.domain.importer.ExternalSqliteStructuredFieldParser
import com.example.ui.theme.DaleelElevation
import com.example.ui.theme.DaleelSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ExternalExplorerTab(val title: String) {
    TABLES("الجداول"),
    RELATIONSHIPS("العلاقات"),
    SEARCH("البحث")
}

/**
 * Content for the app-level Scaffold/NavHost content slot.
 *
 * The root Scaffold already owns the status-bar insets, TopAppBar and navigation layout.
 * This screen intentionally does not create a second Scaffold or apply status-bar insets,
 * so its content starts exactly below the shared app bar.
 */
@Composable
fun ExternalDbExplorerScreen(
    sources: List<ExternalSqliteSourceEntity>,
    initialTarget: ExternalSqliteExplorerRepository.RecordTarget? = null,
    onLoadInitialRecord: suspend (Long, String, Long) ->
        Pair<ExternalSqliteExplorerRepository.Schema, ExternalSqliteExplorerRepository.RecordDetails> =
        { _, _, _ -> throw IllegalStateException("تعذر تحميل السجل المرتبط من المستودع.") },
    onInitialTargetConsumed: () -> Unit = {}
) {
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
    var selectedTab by remember { mutableStateOf(ExternalExplorerTab.TABLES) }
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

    fun clearSourceSelection() {
        selectedSource = null
        schema = null
        selectedTable = null
        page = null
        details = null
        searchHits = emptyList()
        searchText = ""
        selectedTab = ExternalExplorerTab.TABLES
        error = null
    }

    fun openSource(source: ExternalSqliteSourceEntity) {
        selectedSource = source
        schema = null
        selectedTable = null
        page = null
        searchHits = emptyList()
        details = null
        searchText = ""
        selectedTab = ExternalExplorerTab.TABLES
        runTask {
            schema = ExternalSqliteExplorerRepository.inspect(
                source,
                passphrase.takeIf { source.encrypted }
            )
        }
    }

    fun openTable(source: ExternalSqliteSourceEntity, tableName: String) {
        selectedTab = ExternalExplorerTab.TABLES
        selectedTable = tableName
        page = null
        details = null
        runTask {
            page = ExternalSqliteExplorerRepository.firstPage(
                source,
                tableName,
                passphrase.takeIf { source.encrypted }
            )
        }
    }

    LaunchedEffect(initialTarget, sources) {
        val target = initialTarget ?: return@LaunchedEffect
        // The source Flow starts empty before Room emits its first snapshot; wait for it.
        if (sources.isEmpty()) return@LaunchedEffect
        val source = sources.firstOrNull { it.id == target.sourceId }
        if (source == null) {
            error = "قاعدة البيانات المطلوبة لم تعد مسجلة."
            onInitialTargetConsumed()
            return@LaunchedEffect
        }
        selectedSource = source
        selectedTable = target.table
        selectedTab = ExternalExplorerTab.TABLES
        page = null
        details = null
        busy = true
        error = null
        try {
            val (loadedSchema, loadedDetails) =
                onLoadInitialRecord(target.sourceId, target.table, target.rowId)
            schema = loadedSchema
            details = loadedDetails
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "تعذر فتح السجل المحدد."
        } finally {
            busy = false
            onInitialTargetConsumed()
        }
    }

    LaunchedEffect(searchText, selectedSource, schema, passphrase, searchMode) {
        val source = selectedSource
        val currentSchema = schema
        val query = searchText.trim()
        if (source == null || currentSchema == null || query.isEmpty()) {
            searchHits = emptyList()
        } else {
            // Debounced indexed lookup keeps typing responsive and leaves SQL off the UI thread.
            delay(250L)
            try {
                searchHits = ExternalSqliteExplorerRepository.searchIndexed(
                    source,
                    currentSchema,
                    query,
                    passphrase.takeIf { source.encrypted },
                    mode = searchMode
                )
                error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "تعذر البحث في قاعدة البيانات الخارجية."
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
    ) {
        if (selectedSource == null) {
            ExplorerSectionHeading(
                title = "مصادر SQLite المرتبطة",
                subtitle = "استعرض الجداول والعلاقات من الملف الخارجي الأصلي بوضع القراءة فقط."
            )
            if (sources.isEmpty()) {
                ExplorerMessageCard(
                    message = "لا توجد قواعد خارجية مسجلة حتى الآن. أضف قاعدة SQLite من شاشة ربط قاعدة البيانات أولاً."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                ) {
                    items(sources, key = { it.id }) { source ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large,
                            elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(DaleelSpacing.md),
                                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
                            ) {
                                Text(
                                    source.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "${source.fileSizeBytes / (1024L * 1024L)} MB • " +
                                        if (source.encrypted) "SQLCipher" else "SQLite",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (source.encrypted) {
                                    OutlinedTextField(
                                        value = passphrase,
                                        onValueChange = { passphrase = it },
                                        label = { Text("كلمة مرور القاعدة") },
                                        modifier = Modifier.fillMaxWidth(),
                                        singleLine = true,
                                        shape = MaterialTheme.shapes.large
                                    )
                                }
                                Button(
                                    onClick = { openSource(source) },
                                    enabled = !busy,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("فتح المستعرض")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val source = selectedSource
            val currentSchema = schema

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            source?.displayName.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if (source?.encrypted == true) "قاعدة مشفرة • SQLCipher" else "قاعدة SQLite خارجية • قراءة فقط",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { clearSourceSelection() },
                        enabled = !busy
                    ) {
                        Text("قاعدة أخرى")
                    }
                }
            }

            if (busy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            error?.let { message ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Text(
                        message,
                        modifier = Modifier.padding(DaleelSpacing.md),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            if (currentSchema == null) {
                if (!busy) {
                    ExplorerMessageCard(
                        message = "تعذر تحميل مخطط القاعدة. تحقق من كلمة المرور ثم أعد فتح المصدر."
                    )
                }
            } else if (source != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "${currentSchema.tables.size} جداول",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "${currentSchema.relationships.size} علاقة مكتشفة",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            runTask {
                                schema = ExternalSqliteExplorerRepository.inspect(
                                    source,
                                    passphrase.takeIf { source.encrypted }
                                )
                                selectedTable = null
                                page = null
                                details = null
                                searchHits = emptyList()
                                selectedTab = ExternalExplorerTab.TABLES
                            }
                        },
                        enabled = !busy
                    ) {
                        Text("إعادة اكتشاف العلاقات")
                    }
                }

                PrimaryTabRow(
                    selectedTabIndex = selectedTab.ordinal,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary
                ) {
                    ExternalExplorerTab.values().forEach { tab ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            text = {
                                Text(
                                    when (tab) {
                                        ExternalExplorerTab.TABLES -> "الجداول ${currentSchema.tables.size}"
                                        ExternalExplorerTab.RELATIONSHIPS -> "العلاقات ${currentSchema.relationships.size}"
                                        ExternalExplorerTab.SEARCH -> "البحث"
                                    }
                                )
                            },
                            modifier = Modifier.padding(horizontal = DaleelSpacing.xxs)
                        )
                    }
                }

                when (selectedTab) {
                    ExternalExplorerTab.TABLES -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            if (selectedTable == null) {
                                item {
                                    ExplorerSectionHeading(
                                        title = "جداول قاعدة البيانات",
                                        subtitle = "اختر جدولاً لعرض صفوفه وتفاصيل السجلات والارتباطات."
                                    )
                                }
                                items(currentSchema.tables, key = { it.name }) { table ->
                                    val tableRelations = currentSchema.relationships.filter {
                                        it.childTable == table.name || it.parentTable == table.name
                                    }
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (table.hasRowId) {
                                                    Modifier.clickable { openTable(source, table.name) }
                                                } else {
                                                    Modifier
                                                }
                                            ),
                                        shape = MaterialTheme.shapes.large,
                                        elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(DaleelSpacing.md),
                                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
                                        ) {
                                            Text(
                                                table.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                "عدد الصفوف التقديري: ${table.estimatedRows?.toString() ?: "غير متاح"} • " +
                                                    "${table.columns.size} أعمدة • ${table.indexedColumns.size} أعمدة مفهرسة",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
                                            tableRelations.forEach { relation ->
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
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                                    ) {
                                        OutlinedButton(
                                            onClick = {
                                                selectedTable = null
                                                page = null
                                                details = null
                                            }
                                        ) {
                                            Text("قائمة الجداول")
                                        }
                                        Text(
                                            selectedTable.orEmpty(),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                val currentPage = page
                                currentPage?.rows?.let { rows ->
                                    items(rows, key = { "${it.table}-${it.rowId}" }) { record ->
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    runTask {
                                                        details = ExternalSqliteExplorerRepository.details(
                                                            source,
                                                            currentSchema,
                                                            record.table,
                                                            record.rowId,
                                                            passphrase.takeIf { source.encrypted }
                                                        )
                                                    }
                                                },
                                            shape = MaterialTheme.shapes.large,
                                            elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                                            colors = CardDefaults.cardColors(
                                                containerColor = MaterialTheme.colorScheme.surface
                                            )
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(DaleelSpacing.md),
                                                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                                            ) {
                                                Text(
                                                    "ROWID: ${record.rowId}",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                record.fields.take(3).forEach { (key, value) ->
                                                    Text(
                                                        "$key: ${value.orEmpty()}",
                                                        style = MaterialTheme.typography.bodySmall
                                                    )
                                                }
                                                Text(
                                                    "عرض السجل والارتباطات",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                                if (currentPage == null && busy) {
                                    item {
                                        ExplorerLoadingCard()
                                    }
                                }
                                if (currentPage?.hasMore == true && currentPage.nextRowId != null) {
                                    item {
                                        Button(
                                            onClick = {
                                                runTask {
                                                    val next = ExternalSqliteExplorerRepository.nextPage(
                                                        source,
                                                        selectedTable!!,
                                                        currentPage.nextRowId,
                                                        passphrase.takeIf { source.encrypted }
                                                    )
                                                    page = currentPage.copy(
                                                        rows = currentPage.rows + next.rows,
                                                        nextRowId = next.nextRowId,
                                                        hasMore = next.hasMore
                                                    )
                                                }
                                            },
                                            enabled = !busy,
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("تحميل 100 سجل إضافي")
                                        }
                                    }
                                }
                                details?.let { recordDetails ->
                                    item {
                                        ExplorerRecordDetailsCard(recordDetails)
                                    }
                                }
                            }
                        }
                    }

                    ExternalExplorerTab.RELATIONSHIPS -> {
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(bottom = 104.dp),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
                            item {
                                ExplorerSectionHeading(
                                    title = "العلاقات المكتشفة",
                                    subtitle = "العلاقات الخارجية ومفاتيح الربط المكتشفة في المخطط الأصلي."
                                )
                            }
                            if (currentSchema.relationships.isEmpty()) {
                                item {
                                    ExplorerMessageCard(
                                        message = "لم تُكتشف علاقات بين جداول هذه القاعدة. يمكنك استعراض الجداول والبحث في الفهارس الأصلية."
                                    )
                                }
                            } else {
                                items(
                                    currentSchema.relationships,
                                    key = {
                                        "${it.childTable}.${it.childColumn}-${it.parentTable}.${it.parentColumn}"
                                    }
                                ) { relation ->
                                    val child = currentSchema.tables.firstOrNull {
                                        it.name == relation.childTable
                                    }
                                    val parent = currentSchema.tables.firstOrNull {
                                        it.name == relation.parentTable
                                    }
                                    val target = child?.takeIf { it.hasRowId }
                                        ?: parent?.takeIf { it.hasRowId }
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .then(
                                                if (target != null) {
                                                    Modifier.clickable { openTable(source, target.name) }
                                                } else {
                                                    Modifier
                                                }
                                            ),
                                        shape = MaterialTheme.shapes.large,
                                        elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(DaleelSpacing.md),
                                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
                                        ) {
                                            Text(
                                                "${relation.childTable}.${relation.childColumn} → " +
                                                    "${relation.parentTable}.${relation.parentColumn}",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                if (relation.inferred) {
                                                    "علاقة مستنتجة من بنية الأعمدة"
                                                } else {
                                                    "مفتاح خارجي (Foreign Key)"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (target != null) {
                                                Text(
                                                    "اضغط لفتح جدول ${target.name}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.secondary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ExternalExplorerTab.SEARCH -> {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
                        ) {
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
                                    "${searchHits.size} نتيجة",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            OutlinedTextField(
                                value = searchText,
                                onValueChange = { searchText = it },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("بحث في الفهارس الأصلية حسب النطاق المختار") },
                                singleLine = true,
                                shape = MaterialTheme.shapes.large
                            )
                            Button(
                                onClick = {
                                    runTask {
                                        searchHits = ExternalSqliteExplorerRepository.searchIndexed(
                                            source,
                                            currentSchema,
                                            searchText,
                                            passphrase.takeIf { source.encrypted },
                                            mode = searchMode
                                        )
                                    }
                                },
                                enabled = !busy && searchText.isNotBlank(),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("بحث سريع")
                            }

                            val unindexedSearchColumns =
                                ExternalSqliteExplorerRepository.unindexedSearchColumns(
                                    currentSchema,
                                    setOf(searchMode)
                                )
                            if (unindexedSearchColumns.isNotEmpty()) {
                                ExplorerMessageCard(
                                    message = "لم يُجرَ مسح كامل للأعمدة غير المفهرسة حفاظاً على أداء القاعدة. " +
                                        "الحقول التي لم يشملها هذا البحث: " +
                                        unindexedSearchColumns.take(8).joinToString("، ") +
                                        (if (unindexedSearchColumns.size > 8) {
                                            "، و${unindexedSearchColumns.size - 8} حقول أخرى. "
                                        } else {
                                            ". "
                                        }) +
                                        "عدم ظهور نتيجة لا يثبت خلو هذه الحقول من القيمة."
                                )
                            }

                            LazyColumn(
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(bottom = 104.dp),
                                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
                            ) {
                                if (searchText.isBlank()) {
                                    item {
                                        ExplorerMessageCard(
                                            message = "اكتب قيمة للبحث في الأعمدة المفهرسة ضمن النطاق المحدد. تتم مطابقة النتائج مع الملف الخارجي الأصلي."
                                        )
                                    }
                                } else if (searchHits.isEmpty() && !busy) {
                                    item {
                                        ExplorerMessageCard(
                                            message = "لا توجد نتائج مطابقة حالياً."
                                        )
                                    }
                                }
                                items(
                                    searchHits,
                                    key = { "${it.table}-${it.rowId}-${it.column}" }
                                ) { hit ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedTable = hit.table
                                                page = null
                                                selectedTab = ExternalExplorerTab.TABLES
                                                runTask {
                                                    details = ExternalSqliteExplorerRepository.details(
                                                        source,
                                                        currentSchema,
                                                        hit.table,
                                                        hit.rowId,
                                                        passphrase.takeIf { source.encrypted }
                                                    )
                                                }
                                            },
                                        shape = MaterialTheme.shapes.large,
                                        elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.low),
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(DaleelSpacing.md),
                                            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                                        ) {
                                            Text(
                                                "${hit.table} • ${hit.column}",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            ExplorerRecordFields(listOf(hit.column to hit.value))
                                            Text(
                                                "ROWID ${hit.rowId} • عرض السجل والارتباطات",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerSectionHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExplorerMessageCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Text(
            message,
            modifier = Modifier.padding(DaleelSpacing.md),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ExplorerLoadingCard() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DaleelSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            CircularProgressIndicator()
            Text(
                "جارٍ تحميل سجلات الجدول...",
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}


private fun explorerFieldGroupTitle(column: String): String = when (column.substringAfterLast('.').lowercase()) {
    "number", "numbers", "phones", "sim_numbers", "search_field", "phone_serial",
    "sim_imei", "imei_number", "imsi", "imsi_number", "sim" -> "الأرقام ومعرّفات الاتصال"
    "name", "names", "phone_accounts" -> "الأسماء والحسابات"
    "phone_more_data_row" -> "بيانات الجهاز والشريحة"
    "card_number", "card_type", "activation_state", "activation_address", "activation_date" ->
        "بيانات البطاقة والتفعيل"
    "created_at", "date", "note", "source", "source_code" -> "السجلات والمصادر"
    else -> "بيانات أخرى"
}

@Composable
private fun ExplorerRecordFields(fields: List<Pair<String, String?>>) {
    fields.groupBy { explorerFieldGroupTitle(it.first) }.forEach { (groupTitle, groupFields) ->
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
        ) {
            Text(
                groupTitle,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            groupFields.forEach { (key, value) ->
                when (key.substringAfterLast('.').lowercase()) {
                    "phone_accounts" -> ExplorerPhoneAccountsPayload(value)
                    "phone_more_data_row" -> ExplorerPhoneMoreDataPayload(value)
                    else -> Column(
                        modifier = Modifier.fillMaxWidth().padding(start = DaleelSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            key,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            value?.takeIf { it.isNotBlank() } ?: "—",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerPhoneAccountsPayload(raw: String?) {
    val accounts = ExternalSqliteStructuredFieldParser.parsePhoneAccounts(raw)
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = DaleelSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
    ) {
        Text(
            "الحسابات المرتبطة",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.secondary
        )
        if (accounts.isEmpty()) {
            Text("لا توجد بيانات حسابات.", style = MaterialTheme.typography.bodySmall)
        }
        accounts.forEach { account ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                ) {
                    Text(
                        account.title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    account.fields.forEach { (key, value) ->
                        Text(
                            "${ExternalSqliteStructuredFieldParser.labelForKey(key)}: $value",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                    account.rawFallback?.let { rawValue ->
                        Text(
                            "تعذر تحليل JSON؛ النص الأصلي محفوظ للعرض:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(rawValue, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorerPhoneMoreDataPayload(raw: String?) {
    val payload = ExternalSqliteStructuredFieldParser.parsePhoneMoreData(raw) ?: return
    Card(
        modifier = Modifier.fillMaxWidth().padding(start = DaleelSpacing.sm),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
        ) {
            Text(
                payload.title,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            payload.fields.forEach { (key, value) ->
                Text(
                    "${ExternalSqliteStructuredFieldParser.labelForKey(key)}: $value",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
            payload.rawFallback?.let { rawValue ->
                Text(
                    "تعذر تحليل JSON؛ النص الأصلي محفوظ للعرض:",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
                Text(
                    rawValue,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }
        }
    }
}

@Composable
private fun ExplorerRecordDetailsCard(
    details: ExternalSqliteExplorerRepository.RecordDetails
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        elevation = CardDefaults.cardElevation(defaultElevation = DaleelElevation.medium),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(DaleelSpacing.md),
            verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xs)
        ) {
            Text(
                "تفاصيل السجل • ${details.record.table}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            ExplorerRecordFields(details.record.fields)
            if (details.unavailableRelations.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(DaleelSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
                    ) {
                        Text(
                            "علاقات لم تُفتح حفاظاً على فهارس المصدر الأصلية",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        details.unavailableRelations.forEach { reason ->
                            Text(
                                reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }
            details.related.forEach { section ->
                Text(
                    section.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
                if (section.records.isEmpty()) {
                    Text(
                        "لا توجد سجلات مرتبطة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                section.records.forEach { related ->
                    Text(
                        "${related.table} • ROWID ${related.rowId}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    ExplorerRecordFields(related.fields)
                }
            }
        }
    }
}
