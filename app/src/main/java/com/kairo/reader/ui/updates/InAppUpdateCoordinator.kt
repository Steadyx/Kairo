package com.kairo.reader.ui.updates

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest

internal interface InAppUpdateCoordinator {
    fun start(launcher: ActivityResultLauncher<IntentSenderRequest>)
    fun stop()
    fun refreshUpdateState()
    fun checkForUpdates(onResult: (InAppUpdateCheckResult) -> Unit)
    fun perform(action: InAppUpdateAction)
    fun dismiss(prompt: InAppUpdatePrompt)
    fun onUpdateFlowResult(resultCode: Int)
}

internal enum class InAppUpdateAction {
    START_UPDATE,
    RESTART_TO_INSTALL,
}
