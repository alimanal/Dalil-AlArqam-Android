package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Dataset
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.UploadFile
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
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.example.ui.components.FirstRunSecuritySetupScreen
import com.example.ui.components.ManualLockScreen
import com.example.ui.components.PhoneDetailsBottomSheet
import com.example.ui.components.UserLoginScreen
import com.example.ui.components.PinGateDialog
import com.example.ui.navigation.AppRoute
import com.example.ui.screens.AppInfoScreen
import com.example.ui.screens.BackupRestoreScreen
import com.example.ui.screens.CategoriesScreen
import com.example.ui.screens.ExceptionsScreen
import com.example.ui.screens.HomeDashboardScreen
import com.example.ui.screens.ImportDatabaseScreen
import com.example.ui.screens.ImportSpreadsheetScreen
import com.example.ui.screens.InvalidNumbersScreen
import com.example.ui.screens.ManageDatabaseScreen
import com.example.ui.screens.ManageSourcesScreen
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SecuritySettingsScreen
import com.example.ui.theme.DaleelTheme
import com.example.security.AppUserRole
import com.example.security.UserAccountManager
import com.example.ui.viewmodel.BackupViewModel
import com.example.ui.viewmodel.DaleelViewModel
import com.example.ui.viewmodel.ImportViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialLookupPhone = intent?.getStringExtra("lookup_phone")
        setContent {
            DaleelRootApp(initialLookupPhone = initialLookupPhone)
        }
    }
}

private data class DrawerNavItem(
    val title: String,
    val icon: ImageVector,
    val route: AppRoute,
    val testTag: String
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
    mainVm: DaleelViewModel = viewModel(),
    importVm: ImportViewModel = viewModel(),
    backupVm: BackupViewModel = viewModel()
) {
    val context = LocalContext.current
    val securityState by mainVm.securityState.collectAsStateWithLifecycle()
    val accountManager = (context.applicationContext as DaleelApplication).container.userAccounts
    val session by accountManager.session.collectAsStateWithLifecycle()
    var standardUserConfigured by remember { mutableStateOf(accountManager.isStandardUserConfigured()) }

    LaunchedEffect(session) {
        if (session != null) {
            delay(UserAccountManager.SESSION_TIMEOUT_MS)
            accountManager.currentRole()
        }
    }
    val prefs by mainVm.userPreferences.collectAsStateWithLifecycle()

    var setupAcknowledged by remember(securityState.isOwnerConfigured) {
        mutableStateOf(securityState.isOwnerConfigured)
    }

    DaleelTheme(themeMode = prefs.themeMode) {
        if (!securityState.isOwnerConfigured || !setupAcknowledged) {
            FirstRunSecuritySetupScreen(
                onSetupPin = { pin -> mainVm.setupOwnerPin(pin) },
                onCompleted = { setupAcknowledged = true }
            )
            return@DaleelTheme
        }

        if (securityState.isAppManuallyLocked) {
            ManualLockScreen(
                onVerifyPin = { pin -> mainVm.verifyPin(pin) },
                onResetPinWithRecovery = { key, newPin -> mainVm.resetPinWithRecoveryKey(key, newPin) }
            )
            return@DaleelTheme
        }

        if (session == null) {
            UserLoginScreen(
                standardUserConfigured = accountManager.isStandardUserConfigured(),
                onOwnerLogin = { mainVm.verifyPin(it) },
                onStandardLogin = { accountManager.verifyStandardPin(it) }
            )
            return@DaleelTheme
        }

        val isOwner = session?.role == AppUserRole.OWNER

        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentDestination = navBackStackEntry?.destination
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }

        val stats by mainVm.stats.collectAsStateWithLifecycle()
        val searchQuery by mainVm.searchQuery.collectAsStateWithLifecycle()
        val searchResponse by mainVm.searchResponse.collectAsStateWithLifecycle()
        val isSearching by mainVm.isSearching.collectAsStateWithLifecycle()
        val allEntries by mainVm.allEntries.collectAsStateWithLifecycle()
        val nameOnlyEntries by mainVm.nameOnlyEntries.collectAsStateWithLifecycle()
        val invalidEntries by mainVm.invalidPhoneEntries.collectAsStateWithLifecycle()
        val duplicates by mainVm.duplicateRecords.collectAsStateWithLifecycle()
        val phonesMultiNames by mainVm.phonesWithMultipleNames.collectAsStateWithLifecycle()
        val namesMultiPhones by mainVm.namesWithMultiplePhones.collectAsStateWithLifecycle()
        val sources by mainVm.importSources.collectAsStateWithLifecycle()
        val selectedSourceEntries by mainVm.selectedSourceEntries.collectAsStateWithLifecycle()
        val categories by mainVm.categories.collectAsStateWithLifecycle()
        val exceptions by mainVm.exceptions.collectAsStateWithLifecycle()
        val phoneDetailSheet by mainVm.phoneDetailSheet.collectAsStateWithLifecycle()
        val testLookupResult by mainVm.testLookupResult.collectAsStateWithLifecycle()
        val statusMsg by mainVm.statusMessage.collectAsStateWithLifecycle()

        val sheetState by importVm.sheetState.collectAsStateWithLifecycle()
        val dbState by importVm.dbState.collectAsStateWithLifecycle()
        val backupState by backupVm.uiState.collectAsStateWithLifecycle()

        var callerStatus by remember { mutableStateOf(CallCapabilitiesHelper.getStatus(context)) }
        var pendingPinAction by remember { mutableStateOf<PendingPinAction?>(null) }

        LaunchedEffect(initialLookupPhone) {
            if (!initialLookupPhone.isNullOrBlank()) {
                mainVm.onSearchQueryChanged(initialLookupPhone)
                navController.navigate(AppRoute.Search)
            }
        }

        LaunchedEffect(statusMsg) {
            statusMsg?.let {
                snackbarHostState.showSnackbar(it)
                mainVm.clearStatusMessage()
            }
        }

        fun navigateTo(route: AppRoute) {
            navController.navigate(route) {
                launchSingleTop = true
            }
        }

        val drawerSections = remember {
            listOf(
                DrawerNavItem("الرئيسية والإحصائيات", Icons.Filled.Home, AppRoute.Home, "nav_home"),
                DrawerNavItem("البحث", Icons.Filled.Search, AppRoute.Search, "nav_search"),
                DrawerNavItem("استيراد Excel / CSV / VCF", Icons.Filled.TableChart, AppRoute.ImportSpreadsheet, "nav_import_sheet"),
                DrawerNavItem("استيراد قواعد بيانات DB", Icons.Filled.Dataset, AppRoute.ImportDatabase, "nav_import_db"),
                DrawerNavItem("إدارة قاعدة البيانات", Icons.Filled.Storage, AppRoute.ManageDatabase(0), "nav_manage_db"),
                DrawerNavItem("إدارة الملفات المستوردة", Icons.Filled.FolderOpen, AppRoute.ManageSources, "nav_sources"),
                DrawerNavItem("قائمة الأرقام غير الصالحة", Icons.Filled.ErrorOutline, AppRoute.InvalidNumbers, "nav_invalid"),
                DrawerNavItem("قائمة الاستثناءات", Icons.Filled.Block, AppRoute.Exceptions, "nav_exceptions"),
                DrawerNavItem("إدارة التصنيفات", Icons.Filled.Category, AppRoute.Categories, "nav_categories"),
                DrawerNavItem("النسخ الاحتياطي والاستعادة", Icons.Filled.Backup, AppRoute.BackupRestore, "nav_backup"),
                DrawerNavItem("إعدادات الأمان والمالك", Icons.Filled.Security, AppRoute.SecuritySettings, "nav_security"),
                DrawerNavItem("معلومات التطبيق", Icons.Filled.Info, AppRoute.AppInfo, "nav_info")
            )
        }

        val screenTitle = when {
            currentDestination?.hasRoute<AppRoute.Home>() == true -> "دليل الأرقام"
            currentDestination?.hasRoute<AppRoute.Search>() == true -> "البحث"
            currentDestination?.hasRoute<AppRoute.ImportSpreadsheet>() == true -> "استيراد الجداول"
            currentDestination?.hasRoute<AppRoute.ImportDatabase>() == true -> "استيراد SQLite"
            currentDestination?.hasRoute<AppRoute.ManageDatabase>() == true -> "إدارة قاعدة البيانات"
            currentDestination?.hasRoute<AppRoute.ManageSources>() == true -> "الملفات المستوردة"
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
                ModalDrawerSheet(modifier = Modifier.width(300.dp)) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(vertical = 12.dp)
                    ) {
                        Text(
                            text = "دليل الأرقام",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                        )
                        HorizontalDivider(modifier = Modifier.padding(bottom = 8.dp))
                        (if (isOwner) drawerSections else drawerSections.filter { it.route == AppRoute.Home || it.route == AppRoute.Search || it.route == AppRoute.AppInfo }).forEach { item ->
                            NavigationDrawerItem(
                                label = { Text(item.title) },
                                icon = { Icon(item.icon, contentDescription = null) },
                                selected = false,
                                onClick = {
                                    scope.launch { drawerState.close() }
                                    navigateTo(item.route)
                                },
                                modifier = Modifier
                                    .padding(horizontal = 12.dp, vertical = 2.dp)
                                    .testTag(item.testTag)
                            )
                        }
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
                            title = { Text(screenTitle, fontWeight = FontWeight.Bold) },
                            navigationIcon = {
                                IconButton(
                                    onClick = { scope.launch { drawerState.open() } },
                                    modifier = Modifier.testTag("open_drawer_button")
                                ) {
                                    Icon(Icons.Filled.Menu, contentDescription = "فتح القائمة")
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = { accountManager.logout() },
                                    modifier = Modifier.testTag("topbar_manual_lock_button")
                                ) {
                                    Icon(Icons.Filled.Lock, contentDescription = "تسجيل الخروج")
                                }
                            }
                        )
                    },
                    bottomBar = {
                        if (!isWideScreen) {
                            NavigationBar {
                                NavigationBarItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Home>() == true,
                                    onClick = { navigateTo(AppRoute.Home) },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                    label = { Text("الرئيسية") }
                                )
                                NavigationBarItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Search>() == true,
                                    onClick = { navigateTo(AppRoute.Search) },
                                    icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    label = { Text("البحث") }
                                )
                                if (isOwner) {
                                    NavigationBarItem(
                                        selected = currentDestination?.hasRoute<AppRoute.ImportSpreadsheet>() == true ||
                                            currentDestination?.hasRoute<AppRoute.ImportDatabase>() == true,
                                        onClick = { navigateTo(AppRoute.ImportSpreadsheet) },
                                        icon = { Icon(Icons.Filled.UploadFile, contentDescription = null) },
                                        label = { Text("الاستيراد") }
                                    )
                                    NavigationBarItem(
                                        selected = currentDestination?.hasRoute<AppRoute.ManageDatabase>() == true,
                                        onClick = { navigateTo(AppRoute.ManageDatabase(0)) },
                                        icon = { Icon(Icons.Filled.Storage, contentDescription = null) },
                                        label = { Text("الإدارة") }
                                    )
                                }
                            }
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (isWideScreen) {
                            NavigationRail {
                                NavigationRailItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Home>() == true,
                                    onClick = { navigateTo(AppRoute.Home) },
                                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                                    label = { Text("الرئيسية") }
                                )
                                NavigationRailItem(
                                    selected = currentDestination?.hasRoute<AppRoute.Search>() == true,
                                    onClick = { navigateTo(AppRoute.Search) },
                                    icon = { Icon(Icons.Filled.Search, contentDescription = null) },
                                    label = { Text("البحث") }
                                )
                                if (isOwner) {
                                    NavigationRailItem(
                                        selected = currentDestination?.hasRoute<AppRoute.ImportSpreadsheet>() == true,
                                        onClick = { navigateTo(AppRoute.ImportSpreadsheet) },
                                        icon = { Icon(Icons.Filled.TableChart, contentDescription = null) },
                                        label = { Text("جداول") }
                                    )
                                    NavigationRailItem(
                                        selected = currentDestination?.hasRoute<AppRoute.ImportDatabase>() == true,
                                        onClick = { navigateTo(AppRoute.ImportDatabase) },
                                        icon = { Icon(Icons.Filled.Dataset, contentDescription = null) },
                                        label = { Text("قواعد DB") }
                                    )
                                    NavigationRailItem(
                                        selected = currentDestination?.hasRoute<AppRoute.ManageDatabase>() == true,
                                        onClick = { navigateTo(AppRoute.ManageDatabase(0)) },
                                        icon = { Icon(Icons.Filled.Storage, contentDescription = null) },
                                        label = { Text("الإدارة") }
                                    )
                                }
                            }
                        }

                        NavHost(
                            navController = navController,
                            startDestination = AppRoute.Home,
                            modifier = Modifier
                                .weight(1f)
                                .widthIn(max = 960.dp)
                                .align(Alignment.Top)
                        ) {
                            composable<AppRoute.Home> {
                                HomeDashboardScreen(
                                    stats = stats,
                                    callerStatus = callerStatus,
                                    onNavigate = { if (isOwner || it == AppRoute.Home || it == AppRoute.Search || it == AppRoute.AppInfo) navigateTo(it) },
                                    onManualLock = { if (isOwner) mainVm.lockAppManually() else accountManager.logout() }
                                )
                            }

                            composable<AppRoute.Search> {
                                SearchScreen(
                                    query = searchQuery,
                                    response = searchResponse,
                                    isSearching = isSearching,
                                    onQueryChange = { mainVm.onSearchQueryChanged(it) },
                                    onInspectPhone = { norm, nat -> mainVm.openPhoneDetails(norm, nat) },
                                    onNavigateToImport = { if (isOwner) navigateTo(AppRoute.ImportSpreadsheet) }
                                )
                            }

                            composable<AppRoute.ImportSpreadsheet> {
                                ImportSpreadsheetScreen(
                                    state = sheetState,
                                    onFilePicked = { importVm.loadSpreadsheetUri(it) },
                                    onUpdateMapping = { importVm.updateSheetMapping(it) },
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

                            composable<AppRoute.ImportDatabase> {
                                ImportDatabaseScreen(
                                    state = dbState,
                                    onPickDatabase = { importVm.loadDatabaseUri(it) },
                                    onSubmitPassphrase = { importVm.inspectTempDatabaseWithPassphrase(it) },
                                    onUpdateMapping = { importVm.updateDatabaseMapping(it) },
                                    onGeneratePreview = { importVm.generateDatabasePreview(it) },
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
                                    onReset = { importVm.resetDatabaseImport() }
                                )
                            }

                            composable<AppRoute.ManageDatabase> { backStack ->
                                val route = backStack.toRoute<AppRoute.ManageDatabase>()
                                ManageDatabaseScreen(
                                    initialTab = route.initialTab,
                                    allEntries = allEntries,
                                    nameOnlyEntries = nameOnlyEntries,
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
                                ManageSourcesScreen(
                                    sources = sources,
                                    selectedSourceEntries = selectedSourceEntries,
                                    onSelectSource = { mainVm.loadEntriesForSource(it) },
                                    onDeleteSource = { id ->
                                        pendingPinAction = PendingPinAction(
                                            title = "تأكيد حذف المصدر",
                                            subtitle = "أدخل رمز المالك لحذف الملف/القاعدة وجميع سجلاتها"
                                        ) { mainVm.deleteSource(id) }
                                    }
                                )
                            }

                            composable<AppRoute.InvalidNumbers> {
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
                                BackupRestoreScreen(
                                    state = backupState,
                                    onVerifyPin = { mainVm.verifyPin(it) },
                                    onExportBackup = { uri, pin, rec -> backupVm.exportEncryptedBackup(uri, pin, rec) },
                                    onInspectBackup = { uri, pin, rec -> backupVm.inspectBackupForRestore(uri, pin, rec) },
                                    onConfirmRestore = { backupVm.confirmRestoreBackup() },
                                    onCancelRestore = { backupVm.cancelRestorePreview() }
                                )
                            }

                            composable<AppRoute.SecuritySettings> {
                                SecuritySettingsScreen(
                                    prefs = prefs,
                                    callerStatus = callerStatus,
                                    testLookupResult = testLookupResult,
                                    onRefreshCallerStatus = { callerStatus = CallCapabilitiesHelper.getStatus(context) },
                                    onManualLock = { mainVm.lockAppManually() },
                                    onChangePin = { cur, next -> mainVm.changeOwnerPin(cur, next) },
                                    onResetPinWithRecovery = { rec, next -> mainVm.resetPinWithRecoveryKey(rec, next) },
                                    onThemeModeChange = { mainVm.setThemeMode(it) },
                                    onRegionChange = { mainVm.setDefaultRegion(it) },
                                    onCallerIdToggle = { mainVm.setCallerIdEnabled(it) },
                                    onOverlayToggle = { mainVm.setFloatingOverlayEnabled(it) },
                                    onLockScreenToggle = { mainVm.setShowOnLockScreen(it) },
                                    onSuppressExemptToggle = { mainVm.setSuppressExempted(it) },
                                    onTestCallerLookup = { mainVm.runCallerTestLookup(it) },
                                    standardUserConfigured = standardUserConfigured,
                                    onConfigureStandardUserPin = { pin, confirmation ->
                                        val saved = mainVm.configureStandardUserPin(pin, confirmation)
                                        if (saved) standardUserConfigured = accountManager.isStandardUserConfigured()
                                        saved
                                    }
                                )
                            }

                            composable<AppRoute.AppInfo> {
                                AppInfoScreen()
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
