package com.kairo.reader.ui.updates

import android.app.Activity

// F-Droid manages updates outside the app.
@Suppress("UNUSED_PARAMETER")
internal fun createInAppUpdateCoordinator(
    activity: Activity,
    onPromptChanged: (InAppUpdatePrompt?) -> Unit,
): InAppUpdateCoordinator? = null
