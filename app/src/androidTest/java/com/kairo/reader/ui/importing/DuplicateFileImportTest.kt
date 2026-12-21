package com.kairo.reader.ui.importing

import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.KairoApplication
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.ui.navigation.KairoRoutes
import com.kairo.reader.ui.navigation.rememberKairoUserMessageController
import com.kairo.reader.ui.theme.KairoSnackbarHost
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DuplicateFileImportTest {
    @get:Rule
    val compose = createAndroidComposeRule<TestActivity>()

    @Test
    fun duplicateActionOpensTheMatchedBookOnlyWhenTapped() = runBlocking<Unit> {
        val app = compose.activity.application as KairoApplication
        val source = File.createTempFile("duplicate-", ".txt", app.cacheDir)
        val uri = Uri.fromFile(source)
        var fixtureId: String? = null
        try {
            source.writeText("A unique book for ${source.name}")
            val original = app.libraryRepository.import(uri)
            check(!original.alreadyImported)
            fixtureId = original.book.id.value
            lateinit var coordinator: ImportCoordinator
            compose.setContent {
                val nav = rememberNavController()
                val messages = rememberKairoUserMessageController()
                coordinator = rememberImportCoordinator(app, nav, null, null, null, {}, {}, {}, messages)
                NavHost(nav, startDestination = KairoRoutes.LIBRARY) {
                    composable(KairoRoutes.LIBRARY) { Text("Library fixture") }
                    composable(KairoRoutes.READER) { entry ->
                        Text(requireNotNull(entry.arguments?.getString(KairoRoutes.ARG_BOOK_ID)))
                    }
                }
                KairoSnackbarHost(messages.hostState)
            }
            compose.runOnIdle { coordinator.importFile(uri) }
            val action = compose.activity.getString(R.string.action_open_book)
            compose.waitUntil(10_000) { compose.onAllNodesWithText(action).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Library fixture").assertExists()
            compose.onNodeWithText(action).performClick()
            compose.onNodeWithText(original.book.id.value).assertExists()
        } finally {
            fixtureId?.let { app.libraryRepository.delete(it) }
            source.delete()
        }
    }
}
