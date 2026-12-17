package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.preferences.AppPreferences
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppPreferencesDynamicColorTests {
    @Test
    fun dynamicColorsDefaultToBrandPaletteAndPersistExplicitOptIn() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = AppPreferences(context)
        assertFalse("Material You must be off by default", preferences.preferencesFlow.first().dynamicColorEnabled)
        preferences.setDynamicColorEnabled(true)
        assertTrue("The explicit opt-in must be persisted", preferences.preferencesFlow.first().dynamicColorEnabled)
        preferences.setDynamicColorEnabled(false)
        assertFalse("Turning the option off restores the fixed brand palette", preferences.preferencesFlow.first().dynamicColorEnabled)
    }
}
