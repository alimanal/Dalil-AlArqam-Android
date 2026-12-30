package com.example.ui.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.DaleelApplication
import com.example.data.db.entity.CategoryEntity
import com.example.data.db.entity.DirectoryEntryEntity
import com.example.data.db.entity.ExceptionNumberEntity
import com.example.data.db.entity.ImportSourceEntity
import com.example.data.db.model.CallerLookupResult
import com.example.data.db.model.CategoryWithCount
import com.example.data.db.model.CompactDirectoryManagementEntry
import com.example.data.db.model.DatabaseStats
import com.example.data.db.model.DirectoryEntryWithDetails
import com.example.data.db.model.DuplicateRecordSummary
import com.example.data.db.model.MultiNamePhoneSummary
import com.example.data.db.model.MultiPhoneNameSummary
import com.example.data.db.model.NameFrequency
import com.example.data.db.dao.SmsArchiveAssociation
import com.example.data.preferences.UserPreferencesState
import com.example.domain.search.SearchResponse
import com.example.security.InstallationCodeVerifier
import com.example.security.OwnerInstallationActivationResult
import com.example.security.PinVerificationResult
import com.example.security.PinCheckResult
import com.example.security.SessionPinLoginResult
import com.example.domain.normalization.PhoneNormalizer
import com.example.security.SecurityUiState
import com.example.security.OwnerPermission
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

class DaleelViewModel(application: Application) : AndroidViewModel(application) {

    private val container = (application as DaleelApplication).container
    private val repo = container.repository
    private val searchEngine = container.searchEngine
    val securityManager = container.securityManager
    private val userAccounts = container.userAccounts
    private val prefs = container.preferences
    private val smsArchives = container.smsArchives

    val securityState: StateFlow<SecurityUiState> = securityManager.securityState

    val userPreferences: StateFlow<UserPreferencesState> = prefs.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferencesState())

    val stats: StateFlow<DatabaseStats> = combine(
        repo.observeStats(),
        container.externalSqliteSources.observeAll(),
        smsArchives.observeTotalMessageCount()
    ) { internalStats, externalSources, archivedSmsCount ->
        val enabledSources = externalSources.filter { it.enabled }
        val readySources = enabledSources.filter { it.statisticsState == "READY" }
        internalStats.copy(
            totalArchivedSmsCount = archivedSmsCount,
            externalSqliteSourcesCount = externalSources.size,
            externalSqlitePhoneCellsCount = readySources.sumOf { it.nonEmptyPhoneCount },
            externalSqliteStatisticsPendingCount = enabledSources.count {
                it.statisticsState == "PENDING" || it.statisticsState == "CALCULATING"
            },
            externalSqliteStatisticsUnavailableCount = enabledSources.count {
                it.statisticsState == "MAPPING_STATS_UNAVAILABLE" || it.statisticsState == "FAILED"
            }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DatabaseStats())

    val allEntries: StateFlow<List<DirectoryEntryWithDetails>> = repo.observeAllEntries(500, 0)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val compactManagementEntries: StateFlow<List<CompactDirectoryManagementEntry>> =
        repo.observeCompactManagementEntries(500)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val compactNameOnlyEntries: StateFlow<List<CompactDirectoryManagementEntry>> =
        repo.observeCompactNameOnlyManagementEntries(500)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val nameOnlyEntries: StateFlow<List<DirectoryEntryWithDetails>> = repo.observeNameOnlyEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val invalidPhoneEntries: StateFlow<List<DirectoryEntryWithDetails>> = repo.observeInvalidPhoneEntries()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val duplicateRecords: StateFlow<List<DuplicateRecordSummary>> = repo.observeDuplicates()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val phonesWithMultipleNames: StateFlow<List<MultiNamePhoneSummary>> = repo.observePhonesWithMultipleNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val namesWithMultiplePhones: StateFlow<List<MultiPhoneNameSummary>> = repo.observeNamesWithMultiplePhones()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val importSources: StateFlow<List<ImportSourceEntity>> = repo.observeImportSources()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val categories: StateFlow<List<CategoryWithCount>> = repo.observeCategoriesWithCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val exceptions: StateFlow<List<ExceptionNumberEntity>> = repo.observeExceptions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResponse = MutableStateFlow<SearchResponse?>(null)
    val searchResponse: StateFlow<SearchResponse?> = _searchResponse.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _smsPhoneLinkAssociation = MutableStateFlow<SmsArchiveAssociation?>(null)
    val smsPhoneLinkAssociation: StateFlow<SmsArchiveAssociation?> = _smsPhoneLinkAssociation.asStateFlow()

    private val _selectedSourceEntries = MutableStateFlow<List<DirectoryEntryWithDetails>>(emptyList())
    val selectedSourceEntries: StateFlow<List<DirectoryEntryWithDetails>> = _selectedSourceEntries.asStateFlow()

    private val _phoneDetailSheet = MutableStateFlow<Pair<List<NameFrequency>, List<DirectoryEntryWithDetails>>?>(null)
    val phoneDetailSheet: StateFlow<Pair<List<NameFrequency>, List<DirectoryEntryWithDetails>>?> = _phoneDetailSheet.asStateFlow()

    private val _testLookupResult = MutableStateFlow<CallerLookupResult?>(null)
    val testLookupResult: StateFlow<CallerLookupResult?> = _testLookupResult.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var searchJob: Job? = null
    private var smsArchiveLookupJob: Job? = null
    private var sourceJob: Job? = null

    fun clearSearchState() {
        searchJob?.cancel()
        searchJob = null
        smsArchiveLookupJob?.cancel()
        smsArchiveLookupJob = null
        _smsPhoneLinkAssociation.value = null
        _searchQuery.value = ""
        _searchResponse.value = null
        _isSearching.value = false
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
        searchJob?.cancel()
        smsArchiveLookupJob?.cancel()
        smsArchiveLookupJob = null
        _smsPhoneLinkAssociation.value = null
        if (query.isBlank()) {
            _searchResponse.value = null
            _isSearching.value = false
            return
        }
        scheduleSmsArchiveLookup(query)
        searchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(120)
            if (_searchQuery.value != query) return@launch
            _isSearching.value = true
            try {
                val region = userPreferences.value.defaultRegionCode
                val result = searchEngine.search(query, defaultRegion = region)
                if (_searchQuery.value == query) {
                    _searchResponse.value = result
                }
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e("DaleelSearch", "Search operation failed", error)
                if (_searchQuery.value == query) {
                    _searchResponse.value = SearchResponse(
                        query = query,
                        isPhoneQuery = PhoneNormalizer.looksLikePhoneQuery(query),
                        individualResults = emptyList(),
                        groupedByPhone = emptyList(),
                        elapsedMillis = 0L
                    )
                    _statusMessage.value = "تعذر إكمال البحث بسبب مشكلة في مصدر البيانات. يمكنك إعادة المحاولة."
                }
            } finally {
                if (_searchQuery.value == query) {
                    _isSearching.value = false
                }
            }
        }
    }

    /**
     * Checks the local SMS archives independently from directory search. This runs only
     * for valid phone queries and is cancelled whenever the query changes.
     */
    private fun scheduleSmsArchiveLookup(query: String) {
        if (!PhoneNormalizer.looksLikePhoneQuery(query) ||
            !userAccounts.isAllowed(OwnerPermission.SEARCH_SMS_ASSOCIATIONS)
        ) return

        val normalized = PhoneNormalizer.normalize(query, userPreferences.value.defaultRegionCode)
        if (!normalized.isValid || normalized.normalizedPhone.isBlank()) return

        smsArchiveLookupJob = viewModelScope.launch(Dispatchers.IO) {
            val linked = try {
                smsArchives.findAssociationsAcrossArchives(normalized.normalizedPhone).firstOrNull()
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w("DaleelSmsLink", "Local SMS archive lookup failed", error)
                null
            }
            if (currentCoroutineContext().isActive && _searchQuery.value == query) {
                _smsPhoneLinkAssociation.value = linked
            }
        }
    }

    fun loadEntriesForSource(sourceId: Long) {
        sourceJob?.cancel()
        sourceJob = viewModelScope.launch {
            repo.observeEntriesBySource(sourceId).collect { list ->
                _selectedSourceEntries.value = list
            }
        }
    }

    fun openPhoneDetails(normalizedPhone: String, nationalDigits: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val details = searchEngine.getAllNamesAndEntriesForPhone(normalizedPhone, nationalDigits)
            _phoneDetailSheet.value = details
        }
    }

    fun closePhoneDetails() {
        _phoneDetailSheet.value = null
    }

    fun runCallerTestLookup(rawNumber: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = searchEngine.lookupForCaller(
                rawNumber = rawNumber,
                defaultRegion = userPreferences.value.defaultRegionCode,
                simLabel = "تجربة محلية",
                respectExceptions = userPreferences.value.suppressExemptedNumbers
            )
            _testLookupResult.value = res
        }
    }

    fun addManualEntry(rawName: String, rawPhone: String, categoryId: Long?) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.addManualEntry(rawName, rawPhone, categoryId, userPreferences.value.defaultRegionCode)
            _statusMessage.value = "تمت إضافة السجل بنجاح"
        }
    }

    fun updateEntry(entry: DirectoryEntryEntity, newName: String, newPhone: String, categoryId: Long?) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.updateEntry(entry, newName, newPhone, categoryId, userPreferences.value.defaultRegionCode)
            _statusMessage.value = "تم تحديث السجل بنجاح"
        }
    }

    fun deleteEntry(id: Long) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteEntry(id)
            _statusMessage.value = "تم حذف السجل"
        }
    }

    fun assignCategory(entryId: Long, categoryId: Long?) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.assignCategory(entryId, categoryId)
            _statusMessage.value = "تم تحديث التصنيف"
        }
    }

    fun deleteSource(sourceId: Long) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteSource(sourceId)
            _statusMessage.value = "تم حذف المصدر وجميع سجلاته"
        }
    }

    fun createCategory(name: String, colorHex: String, iconName: String) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repo.createCategory(name, colorHex, iconName) }
                .onSuccess { _statusMessage.value = "تم إنشاء التصنيف" }
                .onFailure { _statusMessage.value = "تعذر إنشاء التصنيف: قد يكون الاسم موجوداً مسبقاً" }
        }
    }

    fun updateCategory(category: CategoryEntity) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repo.updateCategory(category) }
                .onSuccess { _statusMessage.value = "تم تعديل التصنيف" }
                .onFailure { _statusMessage.value = "تعذر تعديل التصنيف" }
        }
    }

    fun deleteCategory(id: Long) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteCategory(id)
            _statusMessage.value = "تم حذف التصنيف"
        }
    }

    fun addException(rawPhone: String, label: String, suppressPopup: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.addException(rawPhone, label, suppressPopup, userPreferences.value.defaultRegionCode)
            _statusMessage.value = "تمت إضافة الرقم إلى قائمة الاستثناءات"
        }
    }

    fun deleteException(id: Long) {
        if (!isOwnerSession()) return
        viewModelScope.launch(Dispatchers.IO) {
            repo.deleteException(id)
            _statusMessage.value = "تمت إزالة الرقم من الاستثناءات"
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setThemeMode(mode) }
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setDynamicColorEnabled(enabled) }
    }

    fun setDefaultRegion(region: String) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setDefaultRegionCode(region) }
    }

    fun setCallerIdEnabled(enabled: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setCallerIdEnabled(enabled) }
    }

    fun setFloatingOverlayEnabled(enabled: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setFloatingOverlayEnabled(enabled) }
    }

    fun setShowOnLockScreen(enabled: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setShowOnLockScreen(enabled) }
    }

    fun setSuppressExempted(enabled: Boolean) {
        if (!isOwnerSession()) return
        viewModelScope.launch { prefs.setSuppressExemptedNumbers(enabled) }
    }

    /**
     * Determines the account role from the entered installation password.
     * The login screen has no role selector and calls this single entry point.
     */
    fun activateWithInstallationCode(pin: String): OwnerInstallationActivationResult {
        val normalizedPin = InstallationCodeVerifier.normalizeDigits(pin)
        return when {
            InstallationCodeVerifier.matchesOwner(normalizedPin) ->
                activateValidatedOwnerInstallation(normalizedPin)

            InstallationCodeVerifier.matchesStandard(normalizedPin) -> {
                // The owner recovery credential stays sealed locally; standard users
                // do not see or receive it during first-install activation.
                runCatching {
                    userAccounts.activateStandardUserFromInstallation(normalizedPin)
                    OwnerInstallationActivationResult.Activated(recoveryKey = null)
                }.getOrElse {
                    OwnerInstallationActivationResult.Failed(
                        it.message ?: "تعذر تهيئة حساب المستخدم"
                    )
                }
            }

            else -> OwnerInstallationActivationResult.InvalidCode
        }
    }

    fun activateOwnerWithInstallationCode(pin: String): OwnerInstallationActivationResult {
        val normalizedPin = InstallationCodeVerifier.normalizeDigits(pin)
        if (!InstallationCodeVerifier.matchesOwner(normalizedPin)) {
            return OwnerInstallationActivationResult.InvalidCode
        }
        return activateValidatedOwnerInstallation(normalizedPin)
    }

    private fun activateValidatedOwnerInstallation(
        normalizedPin: String
    ): OwnerInstallationActivationResult = runCatching {
        val generatedKey = securityManager.initializeOwnerPinFromInstallation(normalizedPin)
        userAccounts.activateOwnerSession()
        OwnerInstallationActivationResult.Activated(
            recoveryKey = generatedKey ?: securityManager.getPendingRecoveryKey()
        )
    }.getOrElse {
        OwnerInstallationActivationResult.Failed(it.message ?: "تعذر تهيئة حساب المدير")
    }

    fun activateStandardWithInstallationCode(pin: String): Boolean {
        val normalizedPin = InstallationCodeVerifier.normalizeDigits(pin)
        if (!InstallationCodeVerifier.matchesStandard(normalizedPin)) return false
        // Keep the owner's recovery key sealed on this installation. It is no longer
        // forced into the login flow and remains available to the owner from Security Settings.
        return runCatching {
            userAccounts.activateStandardUserFromInstallation(normalizedPin)
        }.isSuccess
    }

    fun pendingOwnerRecoveryKey(): String? = securityManager.getPendingRecoveryKey()

    fun acknowledgePendingOwnerRecoveryKey() {
        securityManager.acknowledgePendingRecoveryKey()
    }

    fun verifyPin(pin: String): PinVerificationResult {
        val result = securityManager.verifyOwnerPin(pin)
        if (result is PinVerificationResult.Success) userAccounts.activateOwnerSession()
        return result
    }

    fun verifyStandardUserPin(pin: String): com.example.security.StandardPinResult =
        userAccounts.verifyStandardPin(com.example.security.InstallationCodeVerifier.normalizeDigits(pin))

    /** Resolve the local role from the PIN itself; account roles are never exposed on the login screen. */
    fun verifySessionPin(pin: String): SessionPinLoginResult {
        val normalized = InstallationCodeVerifier.normalizeDigits(pin)
        val ownerCheck = securityManager.checkOwnerPin(normalized)
        val standardCheck = userAccounts.checkStandardPin(normalized)

        if (ownerCheck == PinCheckResult.Match) {
            return when (val checked = securityManager.verifyOwnerPin(normalized)) {
                PinVerificationResult.Success -> {
                    userAccounts.activateOwnerSession()
                    SessionPinLoginResult.Success
                }
                is PinVerificationResult.LockedOut ->
                    SessionPinLoginResult.LockedOut(checked.remainingSeconds)
                else -> SessionPinLoginResult.WrongPin
            }
        }
        if (standardCheck == PinCheckResult.Match) {
            return when (val checked = userAccounts.verifyStandardPin(normalized)) {
                com.example.security.StandardPinResult.Success -> SessionPinLoginResult.Success
                is com.example.security.StandardPinResult.LockedOut ->
                    SessionPinLoginResult.LockedOut(checked.remainingSeconds)
                else -> SessionPinLoginResult.WrongPin
            }
        }

        val activeLockout = listOf(ownerCheck, standardCheck)
            .filterIsInstance<PinCheckResult.LockedOut>()
            .maxByOrNull { it.remainingSeconds }
        if (activeLockout != null) {
            return SessionPinLoginResult.LockedOut(activeLockout.remainingSeconds)
        }
        if (ownerCheck == PinCheckResult.NotConfigured && standardCheck == PinCheckResult.NotConfigured) {
            return SessionPinLoginResult.NotConfigured
        }

        var ownerResult: PinVerificationResult? = null
        if (ownerCheck != PinCheckResult.NotConfigured) ownerResult = securityManager.verifyOwnerPin(normalized)
        var standardResult: com.example.security.StandardPinResult? = null
        if (standardCheck != PinCheckResult.NotConfigured) standardResult = userAccounts.verifyStandardPin(normalized)
        val newlyLocked = when {
            ownerResult is PinVerificationResult.LockedOut -> ownerResult.remainingSeconds
            standardResult is com.example.security.StandardPinResult.LockedOut -> standardResult.remainingSeconds
            else -> null
        }
        return newlyLocked?.let { SessionPinLoginResult.LockedOut(it) } ?: SessionPinLoginResult.WrongPin
    }

    fun logoutSession() {
        userAccounts.logout()
    }

    fun configureStandardUserPin(pin: String, confirmation: String): Boolean {
        if (!isOwnerSession() || pin != confirmation) return false
        return runCatching { userAccounts.configureStandardPin(pin) }.isSuccess
    }

    private fun isOwnerSession(): Boolean =
        userAccounts.currentRole() == com.example.security.AppUserRole.OWNER

    fun setupOwnerPin(pin: String): String = securityManager.setupOwnerPinAndGenerateRecoveryKey(pin)

    fun activateOwnerSession() {
        if (securityManager.isOwnerConfigured()) userAccounts.activateOwnerSession()
    }

    fun changeOwnerPin(currentPin: String, newPin: String): PinVerificationResult {
        if (!isOwnerSession()) return PinVerificationResult.NotConfigured
        return securityManager.changeOwnerPin(currentPin, newPin)
    }

    fun resetPinWithRecoveryKey(recoveryKey: String, newPin: String): Boolean =
        securityManager.verifyRecoveryKeyAndResetPin(recoveryKey, newPin)

    fun lockAppManually() {
        if (!isOwnerSession()) return
        userAccounts.logout()
        securityManager.lockUiManually()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}
