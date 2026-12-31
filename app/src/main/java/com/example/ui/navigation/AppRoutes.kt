package com.example.ui.navigation

import kotlinx.serialization.Serializable

sealed interface AppRoute {
    @Serializable data object Home : AppRoute
    @Serializable data object Search : AppRoute
    @Serializable data object SearchByName : AppRoute
    @Serializable data object SearchByPhone : AppRoute
    @Serializable data object ImportSpreadsheet : AppRoute
    @Serializable data object SmsArchives : AppRoute
    @Serializable data object SmsAssociationSearch : AppRoute
    @Serializable data object ImportDatabase : AppRoute
    @Serializable data class ManageDatabase(val initialTab: Int = 0) : AppRoute
    @Serializable data object ManageSources : AppRoute
    @Serializable data object ExternalDbExplorer : AppRoute
    @Serializable data object InvalidNumbers : AppRoute
    @Serializable data object Exceptions : AppRoute
    @Serializable data object Categories : AppRoute
    @Serializable data object BackupRestore : AppRoute
    @Serializable data object SecuritySettings : AppRoute
    @Serializable data object AppInfo : AppRoute
}
