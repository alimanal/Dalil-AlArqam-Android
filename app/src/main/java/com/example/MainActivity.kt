package com.example
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.SideEffect
import androidx.core.graphics.drawable.toDrawable
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Dataset
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.caller.CallCapabilitiesHelper
import com.example.caller.CallerOverlayManager
import com.example.ui.components.PhoneDetailsBottomSheet
import com.example.ui.components.InstallationAccessScreen
import com.example.ui.components.SessionLoginScreen
import com.example.ui.components.PinGateDialog
import com.example.ui.navigation.AppRoute
import com.example.ui.screens.AppInfoScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.CategoriesScreen
import com.example.ui.screens.ExceptionsScreen
import com.example.ui.screens.ExternalDbExplorerScreen
import com.example.ui.screens.HomeDashboardScreen
import com.example.ui.screens.ImportDatabaseScreen
import com.example.ui.screens.ImportSpreadsheetScreen
import com.example.ui.screens.InvalidNumbersScreen
import com.example.ui.screens.ManageDatabaseScreen
import com.example.ui.screens.ManageSourcesScreen
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SearchScreenMode
import com.example.ui.screens.SearchCarrierFilter
import com.example.ui.screens.SearchModeChooserScreen
import com.example.ui.screens.SmsArchiveScreen
import com.example.ui.screens.SmsAssociationSearchScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.DaleelTheme
import com.example.security.AppUserRole
import com.example.security.OwnerPermission
import com.example.security.OwnerInstallationActivationResult
import com.example.security.UserAccountManager
import com.example.ui.viewmodel.BackupViewModel
import com.example.ui.viewmodel.DaleelViewModel
import com.example.ui.viewmodel.ImportViewModel
import com.example.ui.viewmodel.SmsArchiveViewModel
import com.example.ui.viewmodel.SmsColumnRole
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.hazeEffect

class MainActivity : ComponentActivity() {
    private var externalRecordLaunchTarget by mutableStateOf<com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialLookupPhone = intent?.getStringExtra("lookup_phone")
        externalRecordLaunchTarget = readExternalRecordTarget(intent)
        val daleelApplication = application as DaleelApplication
        daleelApplication.startDatabaseStartupCheck()
        setContent {
            val startupState by daleelApplication.databaseStartupState.collectAsStateWithLifecycle()
            when {
                startupState.isChecking -> DatabaseStartupLoadingScreen()
                startupState.errorMessage != null -> DatabaseStartupRecoveryScreen(
                    message = startupState.errorMessage.orEmpty(),
                    onRetry = { daleelApplication.retryDatabaseStartup() }
                )
                else -> DaleelRootApp(
                    initialLookupPhone = initialLookupPhone,
                    initialExternalRecordTarget = externalRecordLaunchTarget,
                    onExternalRecordTargetConsumed = { externalRecordLaunchTarget = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        externalRecordLaunchTarget = readExternalRecordTarget(intent)
    }

    private fun readExternalRecordTarget(
        intent: Intent?
    ): com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget? {
        val sourceId = intent?.getLongExtra(CallerOverlayManager.EXTRA_EXTERNAL_SOURCE_ID, -1L) ?: -1L
        val table = intent?.getStringExtra(CallerOverlayManager.EXTRA_EXTERNAL_TABLE)?.takeIf { it.isNotBlank() }
            ?: return null
        val rowId = intent.getLongExtra(CallerOverlayManager.EXTRA_EXTERNAL_ROW_ID, -1L)
        if (sourceId <= 0L || rowId < 0L) return null
        return com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget(
            sourceId = sourceId,
            table = table,
            rowId = rowId
        )
    }
}

@Composable
private fun DatabaseStartupLoadingScreen() {
    DaleelTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                CircularProgressIndicator()
                Text(
                    "جارٍ التحقق من قاعدة البيانات وتهيئة الترقية بأمان",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DatabaseStartupRecoveryScreen(message: String, onRetry: () -> Unit) {
    DaleelTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Filled.ErrorOutline, contentDescription = null,
                    tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(52.dp))
                Text("تعذر فتح قاعدة البيانات", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(
                    "أوقف التطبيق فتح قاعدة البيانات بدلاً من إنشاء قاعدة جديدة أو حذف بياناتك. الملف المشفر الأصلي ما زال محفوظاً على الجهاز.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("إعادة محاولة فتح قاعدة البيانات") }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

internal fun resolveSearchNavigationRoute(route: AppRoute): AppRoute =
    if (route == AppRoute.Search) AppRoute.SearchByName else route

@Composable
private fun PreScaffoldSafeArea(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        color = MaterialTheme.colorScheme.background
    ) { content() }
}

private data class DrawerNavItem(
    val title: String,
    val icon: ImageVector,
    val route: AppRoute,
    val testTag: String,
    val section: String = "عام"
)

private data class PendingPinAction(
    val title: String,
    val subtitle: String,
    val onAuthorized: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DaleelRootApp(
    initialLookupPhone: String? = null,
    initialExternalRecordTarget: com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget? = null,
    onExternalRecordTargetConsumed: () -> Unit = {},
    mainVm: DaleelViewModel = viewModel(),
    importVm: ImportViewModel = viewModel(),
    backupVm: BackupViewModel = viewModel(),
    smsVm: SmsArchiveViewModel = viewModel()
) {
    val context = LocalContext.current
    var pendingSmsCollectionName by remember { mutableStateOf<String?>(null) }
    var pendingSmsCollectionId by remember { mutableStateOf<String?>(null) }
    val smsExcelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val collectionName = pendingSmsCollectionName
        val collectionId = pendingSmsCollectionId
        pendingSmsCollectionName = null
        pendingSmsCollectionId = null
        if (uris.isNotEmpty()) {
            if (collectionName.isNullOrBlank()) smsVm.inspectImports(uris)
            else smsVm.inspectCollectionImports(uris, collectionName, collectionId)
        }
    }
    val securityState by mainVm.securityState.collectAsStateWithLifecycle()
    val accountManager = (context.applicationContext as DaleelApplication).container.userAccounts
    val session by accountManager.session.collectAsStateWithLifecycle()

    LaunchedEffect(session?.role) {
        backupVm.updateSessionRole(session?.role == AppUserRole.OWNER)
    }
    val prefs by mainVm.userPreferences.collectAsStateWithLifecycle()
    var pendingRecoveryKey by remember { mutableStateOf(mainVm.pendingOwnerRecoveryKey()) }

    DaleelTheme(themeMode = prefs.themeMode) {
        val window = context.findActivity()?.window
        val windowBackground = MaterialTheme.colorScheme.background
        SideEffect {
            window?.setBackgroundDrawable(windowBackground.toArgb().toDrawable())
        }
        if (session == null) {
            if (securityState.isOwnerConfigured || accountManager.isStandardUserConfigured()) {
                PreScaffoldSafeArea {
                    SessionLoginScreen(onLogin = { pin -> mainVm.verifySessionPin(pin) })
                }
            } else {
                PreScaffoldSafeArea {
                    InstallationAccessScreen(
                        onActivate = { password ->
                            val result = mainVm.activateWithInstallationCode(password)
                            if (result is OwnerInstallationActivationResult.Activated) {
                                pendingRecoveryKey = result.recoveryKey
                            }
                            result
                        }
                    )
                }
            }
            return@DaleelTheme
        }

        val isOwner = session?.role == AppUserRole.OWNER

        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = navBackStackEntry?.destination
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }
        val navigationHazeState = remember { HazeState() }
        val navigationDividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)

        val searchQuery by mainVm.searchQuery.collectAsStateWithLifecycle()
        val searchResponse by mainVm.searchResponse.collectAsStateWithLifecycle()
        val isSearching by mainVm.isSearching.collectAsStateWithLifecycle()
        val phoneDetailSheet by mainVm.phoneDetailSheet.collectAsStateWithLifecycle()
        val testLookupResult by mainVm.testLookupResult.collectAsStateWithLifecycle()
        val statusMsg by mainVm.statusMessage.collectAsStateWithLifecycle()
        val topBarStats by mainVm.stats.collectAsStateWithLifecycle()
        val smsNavigationState by smsVm.state.collectAsStateWithLifecycle()

        var pendingSearchCarrierFilter by rememberSaveable { mutableStateOf(SearchCarrierFilter.ALL) }
        var pendingPhoneSearch by rememberSaveable { mutableStateOf<String?>(null) }
        var pendingExternalExplorerTarget by remember {
            mutableStateOf<com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget?>(null)
        }
        var skipSearchClearForReverseLookup by remember { mutableStateOf(false) }
        var callerStatus by remember { mutableStateOf(CallCapabilitiesHelper.getStatus(context)) }
        var pendingPinAction by remember { mutableStateOf<PendingPinAction?>(null) }
        val smsFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let { selectedUri ->
                val currentSmsState = smsVm.state.value
                when {
                    currentSmsState.isFolderBatchPreparing -> {
                        smsVm.addFolderToBatch(selectedUri)
                    }
                    currentSmsState.selectedArchiveId != null -> {
                        pendingPinAction = PendingPinAction(
                            title = "تأكيد إضافة مجلد رسائل",
                            subtitle = "أدخل رمز المالك لإضافة ملفات المجلد إلى الأرشيف الحالي"
                        ) { smsVm.inspectImportTree(selectedUri) }
                    }
                    !currentSmsState.selectedCollectionName.isNullOrBlank() -> {
                        val collectionName = currentSmsState.selectedCollectionName
                        val collectionId = currentSmsState.selectedCollectionId
                        pendingPinAction = PendingPinAction(
                            title = "تأكيد إضافة مجلد إلى المسار",
                            subtitle = "أدخل رمز المالك لفحص المجلد وإضافة ملفات SMS المكتشفة إلى المسار «$collectionName»"
                        ) { smsVm.inspectCollectionImportTree(selectedUri, collectionName, collectionId) }
                    }
                    else -> {
                        pendingPinAction = PendingPinAction(
                            title = "تأكيد إنشاء أرشيف رسائل",
                            subtitle = "أدخل رمز المالك لاعتماد مجلد الهاتف كأرشيف مستقل"
                        ) { smsVm.createArchiveFromFolder(selectedUri) }
                    }
                }
            }
        }

        LaunchedEffect(initialLookupPhone) {
            if (!initialLookupPhone.isNullOrBlank()) {
                mainVm.onSearchQueryChanged(initialLookupPhone)
                navController.navigate(AppRoute.SearchByPhone)
            }
        }

        LaunchedEffect(statusMsg) {
            statusMsg?.let {
                snackbarHostState.showSnackbar(it)
                mainVm.clearStatusMessage()
            }
        }

        fun navigateTo(
            route: AppRoute,
            clearSearchQuery: Boolean = false
        ) {
            if (clearSearchQuery && (route == AppRoute.SearchByName || route == AppRoute.SearchByPhone)) {
                mainVm.onSearchQueryChanged("")
            }
            navController.navigate(route) {
                launchSingleTop = true
            }
        }

        LaunchedEffect(initialExternalRecordTarget) {
            val target = initialExternalRecordTarget ?: return@LaunchedEffect
            pendingExternalExplorerTarget = target
            navController.navigate(AppRoute.ExternalDbExplorer) {
                launchSingleTop = true
            }
            onExternalRecordTargetConsumed()
        }

        fun handleUnifiedBack() {
            when {
                currentDestination?.hasRoute<AppRoute.SmsArchives>() == true -> {
                    when {
                        smsNavigationState.isImporting || smsNavigationState.isInspectingFile -> {
                            if (!navController.popBackStack()) navigateTo(AppRoute.Home)
                        }
                        smsNavigationState.selectedPeerPhone != null -> smsVm.closeConversation()
                        smsNavigationState.selectedMessageSearchHit != null -> smsVm.closeMessageSearchConversation()
                        smsNavigationState.selectedArchiveId != null || smsNavigationState.preview != null ->
                            smsVm.clearSelectedArchive()
                        !smsNavigationState.selectedCollectionName.isNullOrBlank() ->
                            smsVm.clearSelectedArchive()
                        else -> if (!navController.popBackStack()) navigateTo(AppRoute.Home)
                    }
                }
                currentDestination?.hasRoute<AppRoute.SmsAssociationSearch>() == true &&
                    smsNavigationState.selectedAssociation != null -> smsVm.closeAssociationConversation()
                else -> if (!navController.popBackStack()) navigateTo(AppRoute.Home)
            }
        }

        BackHandler(enabled = currentDestination?.hasRoute<AppRoute.Home>() != true) {
            handleUnifiedBack()
        }

        val drawerSections = remember {
            listOf(
                DrawerNavItem("الرئيسية", Icons.Filled.Home, AppRoute.Home, "nav_home", "ابدأ"),
                DrawerNavItem("البحث بالاسم", Icons.Filled.Search, AppRoute.SearchByName, "nav_search_name", "ابدأ"),
                DrawerNavItem("البحث بالرقم", Icons.Filled.Search, AppRoute.SearchByPhone, "nav_search_phone", "ابدأ"),
                DrawerNavItem("استيراد Excel وCSV", Icons.Filled.TableChart, AppRoute.ImportSpreadsheet, "nav_import_sheet", "إضافة البيانات"),
                DrawerNavItem("أرشيف رسائل SMS", Icons.Filled.Sms, AppRoute.SmsArchives, "nav_sms_archive", "الرسائل"),
                DrawerNavItem("ارتباطات أرقام SMS", Icons.AutoMirrored.Filled.Message, AppRoute.SmsAssociationSearch, "nav_sms_associations", "الرسائل"),
                DrawerNavItem("استيراد قاعدة SQLite", Icons.Filled.Dataset, AppRoute.ImportDatabase, "nav_import_db", "إضافة البيانات"),
                DrawerNavItem("إدارة الدليل", Icons.Filled.Storage, AppRoute.ManageDatabase(0), "nav_manage_db", "إدارة الدليل"),
                DrawerNavItem("المصادر المستوردة", Icons.Filled.FolderOpen, AppRoute.ManageSources, "nav_sources", "إدارة الدليل"),
                DrawerNavItem("مستعرض القواعد المرتبطة", Icons.Filled.TableChart, AppRoute.ExternalDbExplorer, "nav_external_explorer", "إدارة الدليل"),
                DrawerNavItem("أرقام تحتاج مراجعة", Icons.Filled.ErrorOutline, AppRoute.InvalidNumbers, "nav_invalid", "إدارة الدليل"),
                DrawerNavItem("قائمة الاستثناءات", Icons.Filled.Block, AppRoute.Exceptions, "nav_exceptions", "إدارة الدليل"),
                DrawerNavItem("التصنيفات", Icons.Filled.Category, AppRoute.Categories, "nav_categories", "إدارة الدليل"),
                DrawerNavItem("النسخ الاحتياطي", Icons.Filled.Backup, AppRoute.BackupRestore, "nav_backup", "الحماية"),
                DrawerNavItem("الأمان والإعدادات", Icons.Filled.Security, AppRoute.SecuritySettings, "nav_security", "الحماية"),
                DrawerNavItem("حول التطبيق", Icons.Filled.Info, AppRoute.AppInfo, "nav_info", "معلومات")
            )
        }

        val screenTitle = when {
            currentDestination?.hasRoute<AppRoute.Home>() == true -> "دليل الأرقام"
            currentDestination?.hasRoute<AppRoute.SearchByName>() == true -> "البحث بالاسم"
            currentDestination?.hasRoute<AppRoute.SearchByPhone>() == true -> "البحث بالرقم"
            currentDestination?.hasRoute<AppRoute.Search>() == true -> "البحث"
            currentDestination?.hasRoute<AppRoute.ImportSpreadsheet>() == true -> "استيراد الجداول"
            currentDestination?.hasRoute<AppRoute.SmsArchives>() == true -> "أرشيف رسائل SMS"
            currentDestination?.hasRoute<AppRoute.SmsAssociationSearch>() == true -> "ارتباطات أرقام SMS"
            currentDestination?.hasRoute<AppRoute.ImportDatabase>() == true -> "استيراد SQLite"
            currentDestination?.hasRoute<AppRoute.ManageDatabase>() == true -> "إدارة قاعدة البيانات"
            currentDestination?.hasRoute<AppRoute.ManageSources>() == true -> "الملفات المستوردة"
            currentDestination?.hasRoute<AppRoute.ExternalDbExplorer>() == true -> "مستعرض القواعد الخارجية"
            currentDestination?.hasRoute<AppRoute.InvalidNumbers>() == true -> "الأرقام غير الصالحة"
            currentDestination?.hasRoute<AppRoute.Exceptions>() == true -> "قائمة الاستثناءات"
            currentDestination?.hasRoute<AppRoute.Categories>() == true -> "إدارة التصنيفات"
            currentDestination?.hasRoute<AppRoute.BackupRestore>() == true -> "النسخ الاحتياطي"
            currentDestination?.hasRoute<AppRoute.SecuritySettings>() == true -> "الأمان والمالك"
            currentDestination?.hasRoute<AppRoute.AppInfo>() == true -> "معلومات التطبيق"
            else -> "دليل الأرقام"
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    modifier = Modifier.width(320.dp).testTag("app_navigation_drawer"),
                    drawerContainerColor = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 12.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.94f),
                                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.86f)
                                        )
                                    ),
                                    shape = MaterialTheme.shapes.extraLarge
                                )
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                                    shape = MaterialTheme.shapes.large
                                ) {
                                    Icon(
                                        Icons.Filled.Storage,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.padding(11.dp).size(26.dp)
                                    )
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("دليل الأرقام", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
                                    Text("دليل محلي • خصوصية أولاً", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.84f))
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f),
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                                shape = MaterialTheme.shapes.large
                            ) {
                                Text(
                                    if (isOwner) "جلسة المدير • إدارة كاملة" else "جلسة المستخدم • البحث",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                                )
                            }
                            Text(
                                "أنت الآن في  •  $screenTitle",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
                            )
                        }
                        val visibleItems = if (isOwner) drawerSections else drawerSections.filter {
                            it.route == AppRoute.Home || it.route == AppRoute.Search ||
                                it.route == AppRoute.SearchByName || it.route == AppRoute.SearchByPhone ||
                                it.route == AppRoute.BackupRestore || it.route == AppRoute.AppInfo ||
                                it.route == AppRoute.SmsAssociationSearch || it.route == AppRoute.ImportDatabase ||
                                it.route == AppRoute.ManageSources || it.route == AppRoute.ExternalDbExplorer
                        }
                        visibleItems.groupBy { it.section }.forEach { (section, sectionItems) ->
                            Text(
                                section,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 7.dp)
                            )
                            sectionItems.forEach { item ->
                                NavigationDrawerItem(
                                    label = {
                                        Text(
                                            if (!isOwner && item.testTag == "nav_import_db") "ربط قاعدة SQLite"
                                            else item.title
                                        )
                                    },
                                    icon = { Icon(item.icon, contentDescription = null) },
                                    selected = when (item.testTag) {
                                        "nav_home" -> currentDestination?.hasRoute<AppRoute.Home>() == true
                                        "nav_search" -> currentDestination?.hasRoute<AppRoute.Search>() == true
                                        "nav_search_name" -> currentDestination?.hasRoute<AppRoute.SearchByName>() == true
                                        "nav_search_phone" -> currentDestination?.hasRoute<AppRoute.SearchByPhone>() == true
                                        "nav_import_sheet" -> currentDestination?.hasRoute<AppRoute.ImportSpreadsheet>() == true
                                        "nav_sms_archive" -> currentDestination?.hasRoute<AppRoute.SmsArchives>() == true
                                        "nav_sms_associations" -> currentDestination?.hasRoute<AppRoute.SmsAssociationSearch>() == true
                                        "nav_import_db" -> currentDestination?.hasRoute<AppRoute.ImportDatabase>() == true
                                        "nav_manage_db" -> currentDestination?.hasRoute<AppRoute.ManageDatabase>() == true
                                        "nav_sources" -> currentDestination?.hasRoute<AppRoute.ManageSources>() == true
                                         "nav_external_explorer" -> currentDestination?.hasRoute<AppRoute.ExternalDbExplorer>() == true
                                        "nav_invalid" -> currentDestination?.hasRoute<AppRoute.InvalidNumbers>() == true
                                        "nav_exceptions" -> currentDestination?.hasRoute<AppRoute.Exceptions>() == true
                                        "nav_categories" -> currentDestination?.hasRoute<AppRoute.Categories>() == true
                                        "nav_backup" -> currentDestination?.hasRoute<AppRoute.BackupRestore>() == true
                                        "nav_security" -> currentDestination?.hasRoute<AppRoute.SecuritySettings>() == true
                                        "nav_info" -> currentDestination?.hasRoute<AppRoute.AppInfo>() == true
                                        else -> false
                                    },
                                    onClick = {
                                        scope.launch { drawerState.close() }
                                        navigateTo(item.route)
                                    },
                                    shape = MaterialTheme.shapes.large,
                                    colors = NavigationDrawerItemDefaults.colors(
                                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f),
                                        selectedIconColor = MaterialTheme.colorScheme.primary,
                                        selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        unselectedTextColor = MaterialTheme.colorScheme.onSurface
                                    ),
                                    modifier = Modifier
                                        .padding(horizontal = 10.dp, vertical = 3.dp)
                                        .heightIn(min = 52.dp)
                                        .testTag(item.testTag)
                                )
                            }
                        }
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                        NavigationDrawerItem(
                            label = { Text("تسجيل الخروج") },
                            icon = { Icon(Icons.Filled.Lock, contentDescription = null) },
                            selected = false,
                            onClick = {
                                scope.launch {
                                    drawerState.close()
                                    smsVm.clearOwnerOnlySearch()
                                    mainVm.logoutSession()
                                }
                            },
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 3.dp)
                                .testTag("drawer_logout_button")
                        )
                    }
                }
            }
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize().pointerInput(accountManager) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent()
                            accountManager.recordActivity()
                        }
                    }
                }
            ) {
                val isWideScreen = maxWidth >= 840.dp

                Scaffold(
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                titleContentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            title = {
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    Text(
                                        screenTitle,
                                        fontWeight = FontWeight.Bold,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.testTag("topbar_screen_title")
                                    )
                                    Text(
                                        if (isOwner) "مساحة الإدارة" else "البحث والاستعلام",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            navigationIcon = {
                                if (currentDestination?.hasRoute<AppRoute.Home>() == true) {
                                    IconButton(
                                        onClick = { scope.launch { drawerState.open() } },
                                        modifier = Modifier.testTag("open_drawer_button")
                                    ) {
                                        Icon(Icons.Filled.Menu, contentDescription = "فتح القائمة")
                                    }
                                } else {
                                    IconButton(
                                        onClick = { handleUnifiedBack() },
                                        modifier = Modifier.testTag("topbar_back_button")
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                                    }
                                }
                            },
                            actions = {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = MaterialTheme.shapes.large,
                                    modifier = Modifier.padding(end = 6.dp).testTag("topbar_internal_number_count")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Text(
                                            topBarStats.totalDistinctNumbers.toString(),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer
                                        )
                                        Text("رقم", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer)
                                    }
                                }
                            }
                        )
                    },

                ) { innerPadding ->
                    Box(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (isWideScreen) {
                            NavigationRail(
                                containerColor = MaterialTheme.colorScheme.surface,
                                header = {
                                    Icon(
                                        Icons.Filled.Storage,
                                        contentDescription = "دليل الأرقام",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(vertical = 16.dp).size(28.dp)
                                    )
                                }
                            ) {
                                NavigationRailItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Home>() == true,
                                    modifier = Modifier.testTag("rail_nav_home"),
                                    onClick = { navigateTo(AppRoute.Home) },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                    label = { Text("الرئيسية") }
                                )
                                NavigationRailItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Search>() == true ||
                                        currentDestination?.hasRoute<AppRoute.SearchByName>() == true ||
                                        currentDestination?.hasRoute<AppRoute.SearchByPhone>() == true,
                                    onClick = { navigateTo(AppRoute.Search) },
                                    modifier = Modifier.testTag("rail_nav_search"),
                                    icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    label = { Text("البحث") }
                                )
                                NavigationRailItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Home>() != true &&
                                        currentDestination?.hasRoute<AppRoute.Search>() != true &&
                                        currentDestination?.hasRoute<AppRoute.SearchByName>() != true &&
                                        currentDestination?.hasRoute<AppRoute.SearchByPhone>() != true,
                                    onClick = { scope.launch { drawerState.open() } },
                                    modifier = Modifier.testTag("rail_nav_more"),
                                    icon = { Icon(Icons.Filled.MoreHoriz, contentDescription = null) },
                                    label = { Text("المزيد") }
                                )
                            }
                        }

                        Box(
                            modifier = Modifier.weight(1f).fillMaxSize(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            NavHost(
                                navController = navController,
                                startDestination = AppRoute.Home,
                                modifier = Modifier.widthIn(max = 960.dp).fillMaxSize().hazeSource(state = navigationHazeState)
                            ) {
                            composable<AppRoute.Home> {
                                val stats by mainVm.stats.collectAsStateWithLifecycle()
                                HomeDashboardScreen(
                                    stats = stats,
                                    callerStatus = callerStatus,
                                    isOwner = isOwner,
                                    onQuickSearch = { query ->
                                        mainVm.onSearchQueryChanged(query)
                                        navigateTo(when {
                                            query.isBlank() -> AppRoute.Search
                                            query.any { it.isDigit() } -> AppRoute.SearchByPhone
                                            else -> AppRoute.SearchByName
                                        })
                                    },
                                    onCarrierFilterSelected = { filter ->
                                        pendingSearchCarrierFilter = filter
                                        mainVm.onSearchQueryChanged("")
                                        navigateTo(AppRoute.SearchByPhone)
                                    },
                                    onNavigate = {
                                        if (isOwner || it == AppRoute.Home || it == AppRoute.Search ||
                                            it == AppRoute.SearchByName || it == AppRoute.SearchByPhone ||
                                            it == AppRoute.SmsAssociationSearch || it == AppRoute.AppInfo ||
                                            it == AppRoute.ImportDatabase || it == AppRoute.ManageSources ||
                                            it == AppRoute.ExternalDbExplorer
                                        ) navigateTo(it)
                                    },
                                )
                            }

                            composable<AppRoute.Search> {
                                SearchModeChooserScreen(
                                    onNavigate = { route -> navigateTo(route) }
                                )
                            }

                            composable<AppRoute.SearchByName> {
                                DisposableEffect(Unit) {
                                    onDispose {
                                        if (skipSearchClearForReverseLookup) {
                                            skipSearchClearForReverseLookup = false
                                        } else {
                                            mainVm.clearSearchState()
                                        }
                                    }
                                }
                                val searchQuery by mainVm.searchQuery.collectAsStateWithLifecycle()
                                val searchResponse by mainVm.searchResponse.collectAsStateWithLifecycle()
                                val isSearching by mainVm.isSearching.collectAsStateWithLifecycle()
                                SearchScreen(
                                    query = searchQuery,
                                    response = searchResponse,
                                    isSearching = isSearching,
                                    onQueryChange = { value ->
                                        if (value.isBlank() || !com.example.domain.normalization.PhoneNormalizer.looksLikePhoneQuery(value)) mainVm.onSearchQueryChanged(value)
                                    },
                                    onInspectPhone = { norm, nat -> mainVm.openPhoneDetails(norm, nat) },
                                    onNavigateToImport = if (isOwner) ({ navigateTo(AppRoute.ImportSpreadsheet) }) else null,
                                    onNavigate = { navigateTo(it, clearSearchQuery = false) },
                                    mode = SearchScreenMode.NAME,
                                    initialCarrierFilter = pendingSearchCarrierFilter,
                                    onOpenExternalRecord = { sourceId, table, rowId ->
                                        pendingExternalExplorerTarget =
                                            com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget(
                                                sourceId, table, rowId
                                            )
                                        navigateTo(AppRoute.ExternalDbExplorer, clearSearchQuery = false)
                                    },
                                    onReversePhoneLookup = { normalizedPhone ->
                                        skipSearchClearForReverseLookup = true
                                        pendingPhoneSearch = normalizedPhone
                                        navigateTo(AppRoute.SearchByPhone, clearSearchQuery = false)
                                    }
                                )
                            }

                            composable<AppRoute.SearchByPhone> {
                                val smsPhoneLinkAssociation by mainVm.smsPhoneLinkAssociation.collectAsStateWithLifecycle()
                                DisposableEffect(Unit) {
                                    onDispose { mainVm.clearSearchState() }
                                }
                                LaunchedEffect(Unit) {
                                    val pending = pendingPhoneSearch
                                    if (!pending.isNullOrBlank()) {
                                        pendingPhoneSearch = null
                                        mainVm.onSearchQueryChanged(pending)
                                    }
                                }
                                val searchQuery by mainVm.searchQuery.collectAsStateWithLifecycle()
                                val searchResponse by mainVm.searchResponse.collectAsStateWithLifecycle()
                                val isSearching by mainVm.isSearching.collectAsStateWithLifecycle()
                                SearchScreen(
                                    query = searchQuery,
                                    response = searchResponse,
                                    isSearching = isSearching,
                                    onQueryChange = { value ->
                                        if (value.isBlank() || value.all { it.isDigit() || it in "+()- ./٠١٢٣٤٥٦٧٨٩۰۱۲۳۴۵۶۷۸۹" }) mainVm.onSearchQueryChanged(value)
                                    },
                                    onInspectPhone = { norm, nat -> mainVm.openPhoneDetails(norm, nat) },
                                    onNavigateToImport = if (isOwner) ({ navigateTo(AppRoute.ImportSpreadsheet) }) else null,
                                    onNavigate = { navigateTo(it, clearSearchQuery = false) },
                                    mode = SearchScreenMode.PHONE,
                                    initialCarrierFilter = pendingSearchCarrierFilter,
                                    smsPhoneLink = smsPhoneLinkAssociation,
                                    onOpenSmsPhoneLink = { association, phone ->
                                        smsVm.openLinkedSmsConversation(association, phone)
                                        navigateTo(AppRoute.SmsAssociationSearch, clearSearchQuery = false)
                                    },
                                    onOpenExternalRecord = { sourceId, table, rowId ->
                                        pendingExternalExplorerTarget =
                                            com.example.domain.importer.ExternalSqliteExplorerRepository.RecordTarget(
                                                sourceId, table, rowId
                                            )
                                        navigateTo(AppRoute.ExternalDbExplorer, clearSearchQuery = false)
                                    }
                                )
                            }

                            composable<AppRoute.ImportSpreadsheet> {
                                DisposableEffect(Unit) {
                                    onDispose { importVm.clearSpreadsheetScreenStateOnExit() }
                                }
                                val sheetState by importVm.sheetState.collectAsStateWithLifecycle()
                                ImportSpreadsheetScreen(
                                    state = sheetState,
                                    onFilesPicked = { importVm.loadSpreadsheetUris(it) },
                                    onFolderPicked = { importVm.loadSpreadsheetTree(it) },
                                    onUpdateMapping = { importVm.updateSheetMapping(it) },
                                    onUpdateFolderSource = { order, owner, included ->
                                        importVm.updateFolderSource(order, owner, included)
                                    },
                                    onFolderOwnerLevelChange = { importVm.setFolderOwnerLevel(it) },
                                    onSelectFolderOwnerGroup = { importVm.selectFolderOwnerGroup(it) },
                                    onUpdateFolderOwnerGroup = { key, name -> importVm.updateFolderOwnerGroup(key, name) },
                                    onContinueFolderScan = { importVm.continueFolderTreeScan() },
                                    onGeneratePreview = { importVm.generateSpreadsheetPreview() },
                                    onCommitImportWithPin = {
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد الاستيراد",
                                            subtitle = "أدخل رمز المالك قبل حفظ البيانات المستوردة"
                                        ) {
                                            importVm.executeSpreadsheetImport()
                                        }
                                    },
                                    onApplyReimportWithPin = { add, mod, del ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد تحديث الملف",
                                            subtitle = "أدخل رمز المالك لتطبيق التغييرات المعتمدة"
                                        ) {
                                            importVm.applySpreadsheetReimportDiff(add, mod, del)
                                        }
                                    },
                                    onCancelImport = { importVm.cancelActiveImport() },
                                    onReset = { importVm.resetSpreadsheetImport() }
                                )
                            }

                            composable<AppRoute.SmsArchives> {
                                DisposableEffect(Unit) {
                                    onDispose { smsVm.clearArchiveScreenStateOnExit() }
                                }
                                if (isOwner) {
                                val smsState by smsVm.state.collectAsStateWithLifecycle()
                                SmsArchiveScreen(
                                    state = smsState,
                                    isOwner = isOwner,
                                    onPickArchiveFolder = {
                                        if (isOwner) smsFolderPicker.launch(null)
                                    },
                                    onRenameArchive = { id, name ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إعادة تسمية أرشيف الرسائل",
                                            subtitle = "أدخل رمز المالك لحفظ الاسم الجديد"
                                        ) { smsVm.renameArchive(id, name) }
                                    },
                                    onDeleteArchive = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد حذف أرشيف الرسائل",
                                            subtitle = "أدخل رمز المالك لحذف الأرشيف وجميع محادثاته"
                                        ) { smsVm.deleteArchive(id) }
                                    },
                                    onSelectArchive = { smsVm.selectArchive(it) },
                                    onPickExcel = {
                                        if (isOwner) {
                                            val currentSmsState = smsVm.state.value
                                            pendingSmsCollectionName = currentSmsState.selectedCollectionName
                                                ?.trim()?.takeIf { currentSmsState.selectedArchiveId == null && it.isNotBlank() }
                                            pendingSmsCollectionId = currentSmsState.selectedCollectionId
                                            smsExcelPicker.launch(
                                                arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-excel", "application/vnd.ms-excel.sheet.macroEnabled.12")
                                            )
                                        }
                                    },
                                    onPickCollectionFiles = { collectionName, collectionId ->
                                        if (isOwner && collectionName.isNotBlank()) {
                                            pendingSmsCollectionName = collectionName
                                            pendingSmsCollectionId = collectionId
                                            smsExcelPicker.launch(
                                                arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-excel", "application/vnd.ms-excel.sheet.macroEnabled.12")
                                            )
                                        }
                                    },
                                    onSelectCollection = { collectionName, collectionId -> smsVm.selectCollection(collectionName, collectionId) },
                                    onAttachToExistingOwnerArchive = { smsVm.attachPendingFolderToExistingArchive() },
                                    onCreateSeparateOwnerArchive = { smsVm.createSeparateArchiveForPendingFolder() },
                                    onDismissOwnerArchiveChoice = { smsVm.dismissPendingFolderArchiveChoice() },
                                    onImportPendingFolderAsNewCollection = { smsVm.importPendingFolderAsNewCollection(it) },
                                    onAttachPendingFolderToExistingCollection = { name, id -> smsVm.attachPendingFolderToExistingCollection(name, id) },
                                    onPendingFolderOwnerLevelChange = { smsVm.setPendingFolderOwnerLevel(it) },
                                    onSelectPendingFolderOwnerGroup = { smsVm.selectPendingFolderOwnerGroup(it) },
                                    onUpdatePendingFolderOwnerGroup = { key, name -> smsVm.updatePendingFolderOwnerGroup(key, name) },
                                    onDismissPendingCollectionFolderChoice = { smsVm.dismissPendingCollectionFolderChoice() },
                                    onMoveArchiveToCollection = { id, name, collectionId -> smsVm.moveArchiveToCollection(id, name, collectionId) },
                                    onDetachArchiveFromCollection = { smsVm.detachArchiveFromCollection(it) },
                                    onSelectQueuedPreview = { smsVm.selectQueuedPreview(it) },
                                    onRemovePreview = { smsVm.removePreviewFromQueue(it) },
                                    onPickExcelFolder = {
                                        if (isOwner) {
                                            val current = smsVm.state.value
                                            if (!current.isFolderBatchPreparing &&
                                                current.selectedArchiveId == null &&
                                                current.selectedCollectionName.isNullOrBlank()
                                            ) {
                                                val year = current.archiveBrowseYear.takeIf { current.archiveBrowseLevel > 0 }
                                                val month = current.archiveBrowseMonth.takeIf { current.archiveBrowseLevel > 1 }
                                                smsVm.beginFolderBatch(year, month)
                                            }
                                            smsFolderPicker.launch(null)
                                        }
                                    },
                                    onCreateArchivePath = { year, month, note ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إنشاء مسار أرشيف SMS",
                                            subtitle = "أدخل رمز المالك لإنشاء ${com.example.domain.sms.SmsArchivePeriod.periodLabel(year, month)}"
                                        ) { smsVm.createArchivePath(year, month, note) }
                                    },
                                    onSetTargetArchivePeriod = { year, month ->
                                        smsVm.setTargetArchivePeriod(year, month)
                                    },
                                    onPickFilesForPeriod = { year, month ->
                                        if (isOwner) {
                                            smsVm.setTargetArchivePeriod(year, month)
                                            pendingSmsCollectionName = null
                                            pendingSmsCollectionId = null
                                            smsExcelPicker.launch(
                                                arrayOf("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-excel", "application/vnd.ms-excel.sheet.macroEnabled.12")
                                            )
                                        }
                                    },
                                    onAssignArchivePeriod = { archiveId, year, month ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد تنظيم أرشيف SMS",
                                            subtitle = "أدخل رمز المالك لتعيين السنة والشهر لهذا الأرشيف"
                                        ) { smsVm.assignArchivePeriod(archiveId, year, month) }
                                    },
                                    onSetArchiveManagementMode = { smsVm.setArchiveManagementMode(it) },
                                    onSelectAllArchivesForManagement = { smsVm.selectAllArchivesForManagement() },
                                    onClearArchiveManagementSelection = { smsVm.clearArchiveManagementSelection() },
                                    onToggleArchiveManagementSelection = { smsVm.toggleArchiveManagementSelection(it) },
                                    onMoveSelectedArchivesToYear = { year ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد نقل أرشيفات SMS",
                                            subtitle = "أدخل رمز المالك لنقل الأرشيفات المحددة إلى سنة $year مع الحفاظ على الرسائل والملفات"
                                        ) { smsVm.moveSelectedArchivesToYear(year) }
                                    },
                                    onOpenArchiveYear = { smsVm.openArchiveYear(it) },
                                    onOpenArchiveMonth = { year, month -> smsVm.openArchiveMonth(year, month) },
                                    onBackArchivePeriod = { smsVm.backArchivePeriod() },
                                    onUpdateFolderBatchRouting = { common, year, month ->
                                        smsVm.updateFolderBatchRouting(common, year, month)
                                    },
                                    onUpdateFolderBatchPeriod = { id, year, month ->
                                        smsVm.updateFolderBatchPeriod(id, year, month)
                                    },
                                    onUpdateFolderBatchOwnerLevel = { id, level ->
                                        smsVm.updateFolderBatchOwnerLevel(id, level)
                                    },
                                    onRemoveFolderFromBatch = { smsVm.removeFolderFromBatch(it) },
                                    onPrepareFolderBatch = { smsVm.prepareFolderBatchImport() },
                                    onCancelFolderBatch = { smsVm.cancelFolderBatch() },
                                    onRetryPausedImport = {
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إعادة محاولة استيراد رسائل SMS",
                                            subtitle = "أدخل رمز المالك لاستئناف الدفعة من آخر صف محفوظ مع الحفاظ على الرسائل المثبتة"
                                        ) { smsVm.retryPausedSmsImport() }
                                    },
                                    onStartImport = {
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد استيراد رسائل SMS",
                                            subtitle = smsState.preview?.collectionName?.let { "أدخل رمز المالك لإضافة هذا التفريغ إلى المسار «$it» وربطه بهوية الاسم/الرقم المكتشفة إن توفرت." }
                                                ?: "أدخل رمز المالك لحفظ الرسائل في الأرشيف المحدد"
                                        ) { smsVm.startImport() }
                                    },
                                    onUpdateColumn = { sheet, role, index -> smsVm.updateSheetColumn(sheet, role, index) },
                                    onOwnerIdentityChange = { name, phone -> smsVm.updateOwnerIdentity(name, phone) },
                                    onOwnerPhoneAliasesChange = { smsVm.updateOwnerPhoneAliases(it) },
                                    onIncludeSheet = { sheet, include -> smsVm.setSheetIncluded(sheet, include) },
                                    onExcludeCarriersChange = { smsVm.setExcludeKnownCarriers(it) },
                                    onExcludeAdvertisementsChange = { smsVm.setExcludeAdvertisements(it) },
                                    onExcludeMissedCallNotificationsChange = { smsVm.setExcludeMissedCallNotifications(it) },
                                    onAllowedSendersChange = { smsVm.setAllowedSendersText(it) },
                                    onAllowedPhrasesChange = { smsVm.setAllowedPhrasesText(it) },
                                    onSearchPhone = { smsVm.searchPhone(it) },
                                    onOpenConversation = { smsVm.openConversation(it) },
                                    onLoadMoreMessages = { smsVm.loadMoreConversationMessages() },
                                    onCloseConversation = { smsVm.closeConversation() },
                                    onBackToArchives = { smsVm.clearSelectedArchive() },
                                    onSearchMessagesAcrossArchives = { smsVm.searchMessagesAcrossArchives(it) },
                                    onOpenMessageSearchConversation = { smsVm.openMessageSearchConversation(it) },
                                    onLoadMoreMessageSearchMessages = { smsVm.loadMoreMessageSearchConversation() },
                                    onCloseMessageSearchConversation = { smsVm.closeMessageSearchConversation() },
                                    onFilterMessageSearchConversationByDateRange = { start, end -> smsVm.filterMessageSearchConversationByDateRange(start, end) }
                                )
                                } else {
                                    Text("استعراض أرشيف الرسائل متاح لحساب المالك فقط.")
                                }
                            }

                            composable<AppRoute.SmsAssociationSearch> {
                                DisposableEffect(Unit) {
                                    onDispose { smsVm.clearAssociationSearch() }
                                }
                                val smsState by smsVm.state.collectAsStateWithLifecycle()
                                SmsAssociationSearchScreen(
                                    state = smsState,
                                    isOwner = isOwner,
                                    onSearch = { smsVm.searchAssociationsAcrossArchives(it) },
                                    onOpenConversation = { smsVm.openAssociationConversation(it) },
                                    onCloseConversation = { smsVm.closeAssociationConversation() },
                                    onLoadMoreMessages = { smsVm.loadMoreAssociationMessages() },
                                    onBack = { navController.popBackStack() }
                                )
                            }

                            composable<AppRoute.ImportDatabase> {
                                DisposableEffect(Unit) {
                                    onDispose { importVm.clearDatabaseScreenStateOnExit() }
                                }
                                val dbState by importVm.dbState.collectAsStateWithLifecycle()
                                ImportDatabaseScreen(
                                    state = dbState,
                                    onPickDatabase = { importVm.loadDatabaseUri(it) },
                                    onGenerateSchemaReport = { uri, onReportReady ->
                                        importVm.generateDatabaseSchemaReport(uri, onReportReady)
                                    },
                                    onPickDatabases = { importVm.loadDatabaseUris(it) },
                                    onPickDatabaseFolder = { importVm.loadDatabaseTree(it) },
                                    onSubmitPassphrase = { importVm.inspectTempDatabaseWithPassphrase(it) },
                                    onUpdateMapping = { importVm.updateDatabaseMapping(it) },
                                    onGeneratePreview = { importVm.generateDatabasePreview(it) },
                                    onRegisterExternalSource = { rememberPassphraseForBackground ->
                                        if (isOwner) {
                                            pendingPinAction = PendingPinAction(
                                                title = "تأكيد ربط قاعدة البيانات الخارجية",
                                                subtitle = "أدخل رمز المالك لإضافة مصدر SQLite للبحث المباشر"
                                            ) {
                                                importVm.registerExternalSqliteSource(rememberPassphraseForBackground)
                                            }
                                        } else {
                                            importVm.registerExternalSqliteSource(rememberPassphraseForBackground)
                                        }
                                    },
                                    onCommitImportWithPin = {
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد استيراد قاعدة البيانات",
                                            subtitle = "أدخل رمز المالك قبل حفظ السجلات المستخرجة"
                                        ) {
                                            importVm.executeDatabaseImport()
                                        }
                                    },
                                    onApplyReimportWithPin = { add, mod, del ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد تحديث قاعدة المصدر",
                                            subtitle = "أدخل رمز المالك لتطبيق التغييرات المعتمدة"
                                        ) {
                                            importVm.applyDatabaseReimportDiff(add, mod, del)
                                        }
                                    },
                                    onCancelImport = { importVm.cancelActiveImport() },
                                    onReset = { importVm.resetDatabaseImport() },
                                    externalOnly = !isOwner
                                )
                            }

                            composable<AppRoute.ManageDatabase> { backStack ->
                                val route = backStack.toRoute<AppRoute.ManageDatabase>()
                                val allEntries by mainVm.allEntries.collectAsStateWithLifecycle()
                                val compactEntries by mainVm.compactManagementEntries.collectAsStateWithLifecycle()
                                val nameOnlyEntries by mainVm.nameOnlyEntries.collectAsStateWithLifecycle()
                                val compactNameOnlyEntries by mainVm.compactNameOnlyEntries.collectAsStateWithLifecycle()
                                val duplicates by mainVm.duplicateRecords.collectAsStateWithLifecycle()
                                val phonesMultiNames by mainVm.phonesWithMultipleNames.collectAsStateWithLifecycle()
                                val namesMultiPhones by mainVm.namesWithMultiplePhones.collectAsStateWithLifecycle()
                                val categories by mainVm.categories.collectAsStateWithLifecycle()
                                ManageDatabaseScreen(
                                    initialTab = route.initialTab,
                                    allEntries = allEntries,
                                    compactEntries = compactEntries,
                                    nameOnlyEntries = nameOnlyEntries,
                                    compactNameOnlyEntries = compactNameOnlyEntries,
                                    duplicates = duplicates,
                                    phonesMultiNames = phonesMultiNames,
                                    namesMultiPhones = namesMultiPhones,
                                    categories = categories,
                                    onAddManualEntry = { name, phone, catId ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد الإضافة",
                                            subtitle = "أدخل رمز المالك لإضافة السجل"
                                        ) { mainVm.addManualEntry(name, phone, catId) }
                                    },
                                    onEditEntry = { entry, name, phone, catId ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد التعديل",
                                            subtitle = "أدخل رمز المالك لحفظ تعديل السجل"
                                        ) { mainVm.updateEntry(entry, name, phone, catId) }
                                    },
                                    onDeleteEntry = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد الحذف",
                                            subtitle = "أدخل رمز المالك لحذف السجل"
                                        ) { mainVm.deleteEntry(id) }
                                    },
                                    onInspectPhone = { norm, nat -> mainVm.openPhoneDetails(norm, nat) }
                                )
                            }

                            composable<AppRoute.ManageSources> {
                                val sources by mainVm.importSources.collectAsStateWithLifecycle()
                                val selectedSourceEntries by mainVm.selectedSourceEntries.collectAsStateWithLifecycle()
                                val externalSqliteSources by importVm.externalSqliteSources.collectAsStateWithLifecycle()
                                ManageSourcesScreen(
                                    sources = sources,
                                    selectedSourceEntries = selectedSourceEntries,
                                    externalSqliteSources = externalSqliteSources,
                                    onSelectSource = { mainVm.loadEntriesForSource(it) },
                                    onDeleteSource = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد حذف المصدر",
                                            subtitle = "أدخل رمز المالك لحذف الملف/القاعدة وجميع سجلاتها"
                                        ) { mainVm.deleteSource(id) }
                                    },
                                    onToggleExternalSource = { id, enabled ->
                                        importVm.setExternalSqliteSourceEnabled(id, enabled)
                                    },
                                    onDeleteExternalSource = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد حذف قاعدة SQLite الخارجية",
                                            subtitle = "أدخل رمز المالك لحذف الملف الخارجي وجميع بيانات ربطه"
                                        ) { importVm.deleteExternalSqliteSource(id) }
                                    },
                                    onUnlockExternalSource = { id, passphrase, result ->
                                        importVm.unlockExternalSqliteSource(id, passphrase, result)
                                    },
                                    isOwner = isOwner
                                )
                            }

                            composable<AppRoute.ExternalDbExplorer> {
                                val externalSqliteSources by importVm.externalSqliteSources.collectAsStateWithLifecycle()
                                ExternalDbExplorerScreen(
                                    sources = externalSqliteSources,
                                    initialTarget = pendingExternalExplorerTarget,
                                    onLoadInitialRecord = { sourceId, table, rowId ->
                                        val snapshot = importVm.loadExternalExplorerRecord(sourceId, table, rowId)
                                        snapshot.schema to snapshot.details
                                    },
                                    onInitialTargetConsumed = { pendingExternalExplorerTarget = null }
                                )
                            }

                            composable<AppRoute.InvalidNumbers> {
                                val invalidEntries by mainVm.invalidPhoneEntries.collectAsStateWithLifecycle()
                                val categories by mainVm.categories.collectAsStateWithLifecycle()
                                InvalidNumbersScreen(
                                    invalidEntries = invalidEntries,
                                    categories = categories,
                                    onEditEntry = { entry, name, phone, catId ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد تصحيح الرقم",
                                            subtitle = "أدخل رمز المالك لحفظ التعديل"
                                        ) { mainVm.updateEntry(entry, name, phone, catId) }
                                    },
                                    onDeleteEntry = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد الحذف",
                                            subtitle = "أدخل رمز المالك لحذف السجل"
                                        ) { mainVm.deleteEntry(id) }
                                    }
                                )
                            }

                            composable<AppRoute.Exceptions> {
                                val exceptions by mainVm.exceptions.collectAsStateWithLifecycle()
                                ExceptionsScreen(
                                    exceptions = exceptions,
                                    onAddException = { phone, label, suppress ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إضافة استثناء",
                                            subtitle = "أدخل رمز المالك لإضافة الرقم إلى الاستثناءات"
                                        ) { mainVm.addException(phone, label, suppress) }
                                    },
                                    onDeleteException = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إزالة الاستثناء",
                                            subtitle = "أدخل رمز المالك للحذف"
                                        ) { mainVm.deleteException(id) }
                                    }
                                )
                            }

                            composable<AppRoute.Categories> {
                                val categories by mainVm.categories.collectAsStateWithLifecycle()
                                CategoriesScreen(
                                    categories = categories,
                                    onCreateCategory = { name, color, icon ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد إنشاء تصنيف",
                                            subtitle = "أدخل رمز المالك"
                                        ) { mainVm.createCategory(name, color, icon) }
                                    },
                                    onUpdateCategory = { cat ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد تعديل التصنيف",
                                            subtitle = "أدخل رمز المالك"
                                        ) { mainVm.updateCategory(cat) }
                                    },
                                    onDeleteCategory = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد حذف التصنيف",
                                            subtitle = "أدخل رمز المالك لحذف التصنيف"
                                        ) { mainVm.deleteCategory(id) }
                                    }
                                )
                            }

                            composable<AppRoute.BackupRestore> {
                                DisposableEffect(Unit) {
                                    onDispose { backupVm.clearScreenStateOnExit() }
                                }
                                val backupState by backupVm.uiState.collectAsStateWithLifecycle()
                                val externalSqliteSources by importVm.externalSqliteSources.collectAsStateWithLifecycle()
                                BackupRestoreScreen(
                                    state = backupState,
                                    isOwner = isOwner,
                                    canRestoreDirectory = accountManager.isAllowed(OwnerPermission.BACKUP_RESTORE_DIRECTORY),
                                    canRestoreSmsArchives = accountManager.isAllowed(OwnerPermission.BACKUP_RESTORE_SMS_ARCHIVES),
                                    externalSqliteSources = externalSqliteSources,
                                    onVerifyPin = { mainVm.verifyPin(it) },
                                    onExportBackup = { uri, pin, rec, portableCode, externalIds, backupName ->
                                        backupVm.exportEncryptedBackup(
                                            uri, pin, rec, "DIRECTORY", externalIds,
                                            portableCode, backupName
                                        )
                                    },
                                    onExportSmsBackup = { uri, pin, rec, portableCode, backupName ->
                                        backupVm.exportEncryptedBackup(
                                            uri, pin, rec, "SMS_ARCHIVES",
                                            backupRecoveryCode = portableCode,
                                            backupName = backupName
                                        )
                                    },
                                    onInspectBackup = { uri, pin, rec, standardPin, standardRecoveryCode ->
                                        backupVm.inspectBackupForRestore(
                                            uri, pin, rec, standardPin, standardRecoveryCode
                                        )
                                    },
                                    onConfirmRestore = { backupVm.confirmRestoreBackup() },
                                    onCancelRestore = { backupVm.cancelRestorePreview() }
                                )
                            }

                            composable<AppRoute.SecuritySettings> {
                                if (isOwner) {
                                    SecuritySettingsScreen(
                                        prefs = prefs,
                                        callerStatus = callerStatus,
                                        testLookupResult = testLookupResult,
                                        standardUserConfigured = accountManager.isStandardUserConfigured(),
                                        onConfigureStandardUserPin = { pin, confirmation ->
                                            mainVm.configureStandardUserPin(pin, confirmation)
                                        },
                                        onRefreshCallerStatus = { callerStatus = CallCapabilitiesHelper.getStatus(context) },
                                        onChangePin = { cur, next -> mainVm.changeOwnerPin(cur, next) },
                                        onResetPinWithRecovery = { rec, next -> mainVm.resetPinWithRecoveryKey(rec, next) },
                                        onThemeModeChange = { mainVm.setThemeMode(it) },
                                        onRegionChange = { mainVm.setDefaultRegion(it) },
                                        onCallerIdToggle = { mainVm.setCallerIdEnabled(it) },
                                        onOverlayToggle = { mainVm.setFloatingOverlayEnabled(it) },
                                        onLockScreenToggle = { mainVm.setShowOnLockScreen(it) },
                                        onSuppressExemptToggle = { mainVm.setSuppressExempted(it) },
                                        onTestCallerLookup = { mainVm.runCallerTestLookup(it) },
                                        onShowRecoveryKey = { pendingRecoveryKey ?: mainVm.pendingOwnerRecoveryKey() }
                                    )
                                } else {
                                    Text("إعدادات الأمان متاحة للمدير فقط.")
                                }
                            }

                            composable<AppRoute.AppInfo> {
                                AppInfoScreen()
                            }
                        }
                        }
                    }

                        if (!isWideScreen) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .padding(horizontal = 20.dp)
                                    .windowInsetsPadding(WindowInsets.navigationBars)
                                    .padding(bottom = 12.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
                                    .hazeEffect(
                                        state = navigationHazeState,
                                        style = HazeStyle(
                                            backgroundColor = Color.Transparent,
                                            tints = listOf(
                                                HazeTint(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f))
                                            ),
                                            blurRadius = 28.dp,
                                            noiseFactor = 0.05f
                                        )
                                    )
                                    .border(
                                        width = 1.dp,
                                        brush = Brush.verticalGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.20f),
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                                            )
                                        ),
                                        shape = CircleShape
                                    )
                                    .testTag("floating_glass_navigation")
                            ) {
                                NavigationBar(
                                    modifier = Modifier.fillMaxWidth(),
                                    containerColor = Color.Transparent,
                                    tonalElevation = 0.dp
                                ) {
                                    NavigationBarItem(
                                        selected = currentDestination?.hasRoute<AppRoute.Home>() == true,
                                        modifier = Modifier.testTag("bottom_nav_home"),
                                        onClick = { navigateTo(AppRoute.Home) },
                                        icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                        label = { Text("الرئيسية") },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f)
                                        )
                                    )
                                    NavigationBarItem(
                                        selected = currentDestination?.hasRoute<AppRoute.Search>() == true ||
                                            currentDestination?.hasRoute<AppRoute.SearchByName>() == true ||
                                            currentDestination?.hasRoute<AppRoute.SearchByPhone>() == true,
                                        onClick = { navigateTo(AppRoute.SearchByName) },
                                        modifier = Modifier.testTag("bottom_nav_search"),
                                        icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                        label = { Text("البحث") },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f)
                                        )
                                    )
                                    NavigationBarItem(
                                        selected = currentDestination?.hasRoute<AppRoute.Home>() != true &&
                                            currentDestination?.hasRoute<AppRoute.Search>() != true &&
                                            currentDestination?.hasRoute<AppRoute.SearchByName>() != true &&
                                            currentDestination?.hasRoute<AppRoute.SearchByPhone>() != true,
                                        onClick = { scope.launch { drawerState.open() } },
                                        modifier = Modifier.testTag("bottom_nav_more"),
                                        icon = { Icon(Icons.Filled.MoreHoriz, contentDescription = null) },
                                        label = { Text("المزيد") },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.82f)
                                        )
                                    )
                                }
                            }
                        }
                    
                    }
                }
            }
        }

        phoneDetailSheet?.let { (names, entries) ->
            PhoneDetailsBottomSheet(
                names = names,
                entries = entries,
                onDismiss = { mainVm.closePhoneDetails() },
                canEdit = isOwner,
                onEditEntry = { entry ->
                    mainVm.closePhoneDetails()
                    if (isOwner) navigateTo(AppRoute.ManageDatabase(0))
                }
            )
        }

        pendingPinAction?.let { action ->
            PinGateDialog(
                title = action.title,
                subtitle = action.subtitle,
                onDismiss = { pendingPinAction = null },
                onVerifyPin = { pin -> mainVm.verifyPin(pin) },
                onVerified = {
                    val run = action.onAuthorized
                    pendingPinAction = null
                    run()
                }
            )
        }
    }
}
