package com.example.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController

/**
 * Shared IME completion behavior for form fields.
 * Both Done and Search dismiss the keyboard and release field focus.
 */
@Composable
fun rememberKeyboardDismissActions(): KeyboardActions {
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    return remember(keyboardController, focusManager) {
        KeyboardActions(
            onDone = {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
            },
            onSearch = {
                keyboardController?.hide()
                focusManager.clearFocus(force = true)
            }
        )
    }
}
