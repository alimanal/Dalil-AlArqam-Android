package com.example

import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.fetchSemanticsNodes
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.example.domain.importer.SqliteColumnInfo
import com.example.domain.importer.SqliteForeignKeyInfo
import com.example.domain.importer.SqliteJoinMode
import com.example.domain.importer.SqliteMappingConfig
import com.example.domain.importer.SqliteTableInfo
import com.example.ui.screens.ImportDatabaseScreen
import com.example.ui.screens.SqliteMappingEditorCard
import com.example.ui.theme.DaleelTheme
import com.example.ui.viewmodel.DatabaseImportUiState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SqliteDatabaseImportScreenUiTests {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun logsDbSelectsComprehensiveReadOnlyLinkAndHidesManualJoinEditor() {
        var registerRequested = false
        composeRule.setContent {
            DaleelTheme {
                ImportDatabaseScreen(
                    state = DatabaseImportUiState(
                        fileName = "logsdb.db",
                        tables = logsDbTables()
                    ),
                    onPickDatabase = {},
                    onSubmitPassphrase = {},
                    onUpdateMapping = {},
                    onGeneratePreview = {},
                    onCommitImportWithPin = {},
                    onRegisterExternalSource = { registerRequested = true },
                    onApplyReimportWithPin = { _, _, _ -> },
                    onCancelImport = {},
                    onReset = {}
                )
            }
        }

        composeRule.onNodeWithTag("sqlite_import_screen")
            .performScrollToNode(hasTestTag("sqlite_comprehensive_link_card"))

        composeRule.onNodeWithTag("sqlite_comprehensive_link_card").assertIsDisplayed()
        composeRule.onNodeWithTag("sqlite_comprehensive_auto_link_chip").assertIsSelected()
        composeRule.onNodeWithText("contacts_nambers.row_data_id → rowdata.id", substring = true).assertExists()
        composeRule.onNodeWithText("contacts_nambers2.row_data_id → rowdata.id", substring = true).assertExists()
        composeRule.onNodeWithText("nambers_logs.row_data_id → rowdata.id", substring = true).assertExists()
        composeRule.onNodeWithText("search_logs.row_data_id → rowdata.id", substring = true).assertExists()
        composeRule.onNodeWithText("sources_data.rource_code → sources.source_code", substring = true).assertExists()
        composeRule.onNodeWithText("search_logs — نص البحث: search_field", substring = true).assertExists()
        composeRule.onNodeWithText("rowdata — الحسابات/الاسم: phone_accounts", substring = true).assertExists()
        assertTrue(
            composeRule.onAllNodesWithText("جدول واحد", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )
        assertTrue(
            composeRule.onAllNodesWithText("جدولان مرتبطان", substring = true)
                .fetchSemanticsNodes().isEmpty()
        )

        composeRule.onNodeWithTag("sqlite_comprehensive_link_button").performClick()
        assertTrue(registerRequested)
    }

    @Test
    fun manualPhoneEditorNeverOffersIdOrForeignIdAndSanitizesExistingSelection() {
        var updated: SqliteMappingConfig? = null
        val table = SqliteTableInfo(
            name = "safe_contacts",
            columns = listOf(
                SqliteColumnInfo("id", "INTEGER", isPrimaryKey = true, primaryKeyPosition = 1),
                SqliteColumnInfo("owner_id", "INTEGER", isPrimaryKey = false),
                SqliteColumnInfo("phones", "TEXT", isPrimaryKey = false),
                SqliteColumnInfo("name", "TEXT", isPrimaryKey = false)
            ),
            foreignKeys = listOf(
                SqliteForeignKeyInfo("owner_id", "owners", "id")
            ),
            rowCount = -1,
            sampleRows = emptyList(),
            suggestedNameCol = "name",
            suggestedPhoneCols = listOf("id", "owner_id", "phones")
        )
        val unsafeLegacyConfig = SqliteMappingConfig(
            joinMode = SqliteJoinMode.SINGLE_TABLE,
            namesTable = "safe_contacts",
            nameColumn = "name",
            phonesTable = "safe_contacts",
            phoneColumns = listOf("id", "owner_id", "phones")
        )

        composeRule.setContent {
            DaleelTheme {
                SqliteMappingEditorCard(
                    tables = listOf(table),
                    currentConfig = unsafeLegacyConfig,
                    onUpdateConfig = { updated = it }
                )
            }
        }

        assertTrue(composeRule.onAllNodesWithText("id").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("owner_id").fetchSemanticsNodes().isEmpty())
        composeRule.onNodeWithText("phones").assertIsSelected()
        composeRule.onNodeWithText("phones").performClick()

        assertFalse(updated?.phoneColumns.orEmpty().any { it.equals("id", true) || it.endsWith("_id", true) })
    }

    private fun logsDbTables(): List<SqliteTableInfo> = listOf(
        table("companys_numbers", "number", "sim_numbers", "names", "imsi_number", "imei_number", "card_number", "card_type", "activation_date", "activation_address", "activation_state", primaryKey = "number"),
        table("contacts_nambers", "id", "phones", "name", "sim_imei", "phone_serial", "imsi", "sim", "created_at", "row_data_id", primaryKey = "id"),
        table("contacts_nambers2", "id", "phones", "name", "sim_imei", "phone_serial", "imsi", "sim", "created_at", "row_data_id", primaryKey = "id"),
        table("nambers_logs", "id", "search_field", "sim_imei", "phone_serial", "imsi", "sim", "created_at", "row_data_id", primaryKey = "id"),
        table("search_logs", "id", "search_field", "sim_imei", "phone_serial", "imsi", "sim", "created_at", "row_data_id", primaryKey = "id"),
        table("rowdata", "id", "phone_accounts", "phone_serial", "sim_imei", "sim", "phone_more_data_row", "created_at", primaryKey = "id"),
        table("sources_data", "id", "name", "number", "rource_code", "date", "note", primaryKey = "id"),
        table("sources", "source_code", "source", primaryKey = "source_code")
    )

    private fun table(
        name: String,
        vararg columnNames: String,
        primaryKey: String? = null
    ): SqliteTableInfo = SqliteTableInfo(
        name = name,
        columns = columnNames.map { column ->
            SqliteColumnInfo(
                name = column,
                type = if (column == primaryKey) "TEXT" else "TEXT",
                isPrimaryKey = column == primaryKey,
                primaryKeyPosition = if (column == primaryKey) 1 else 0
            )
        },
        foreignKeys = emptyList(),
        rowCount = -1,
        sampleRows = emptyList()
    )
}
