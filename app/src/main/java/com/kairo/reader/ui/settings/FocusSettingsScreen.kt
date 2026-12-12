@file:Suppress("FunctionNaming", "LongParameterList")

package com.kairo.reader.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.kairo.reader.R
import com.kairo.reader.core.model.UserPreferences

@Composable
fun FocusSettingsScreen(
    preferences: UserPreferences,
    onFocusModeEnabledChange: (Boolean) -> Unit,
    onFocusHideStatusBarChange: (Boolean) -> Unit,
    onFocusPauseNotificationsChange: (Boolean) -> Unit,
    onFocusApplyInReaderChange: (Boolean) -> Unit,
    onFocusApplyInRsvpChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    SettingsScaffold(
        title = stringResource(R.string.focus_settings_title),
        onBack = onBack,
    ) { modifier ->
        SearchableSettingsContent(page = SettingsSearchPage.FOCUS, modifier = modifier) {
            FocusSettingsContent(
                focusModeEnabled = preferences.focusModeEnabled,
                focusHideStatusBar = preferences.focusHideStatusBar,
                focusPauseNotifications = preferences.focusPauseNotifications,
                focusApplyInReader = preferences.focusApplyInReader,
                focusApplyInRsvp = preferences.focusApplyInRsvp,
                onFocusModeEnabledChange = onFocusModeEnabledChange,
                onFocusHideStatusBarChange = onFocusHideStatusBarChange,
                onFocusPauseNotificationsChange = onFocusPauseNotificationsChange,
                onFocusApplyInReaderChange = onFocusApplyInReaderChange,
                onFocusApplyInRsvpChange = onFocusApplyInRsvpChange,
            )
        }
    }
}
