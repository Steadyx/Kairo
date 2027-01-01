package com.kairo.reader.ui.importing

import android.content.Context
import android.content.res.Resources
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import com.kairo.reader.KairoApplication
import com.kairo.reader.R
import com.kairo.reader.data.books.BookImportResult
import com.kairo.reader.data.books.ImportSourceTooLargeException
import com.kairo.reader.data.books.SharedTextImport
import com.kairo.reader.data.books.TextImportRequest
import com.kairo.reader.data.books.WebArticleUrl
import com.kairo.reader.ui.library.ImportUiState
import com.kairo.reader.ui.navigation.KairoRoutes
import com.kairo.reader.ui.navigation.KairoUserMessageController
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.HttpStatusException

private const val IMPORT_PROGRESS_UPDATE_MS = 120L
private const val IMPORT_PROGRESS_FAST_CAP = 0.92f
private const val IMPORT_PROGRESS_SLOW_CAP = 0.985f
private const val IMPORT_PROGRESS_FAST_STEP = 0.08f
private const val IMPORT_PROGRESS_SLOW_STEP = 0.012f
private const val IMPORT_PROGRESS_MIN_SLOW_INCREMENT = 0.001f

internal data class ImportCoordinator(
    val state: ImportUiState,
    val importFile: (Uri) -> Unit,
    val importUrl: (String) -> Unit,
    val importText: (TextImportRequest) -> Unit,
)

@Composable
internal fun rememberImportCoordinator(
    container: KairoApplication,
    navController: NavHostController,
    externalImportUri: Uri?,
    externalArticleUrl: String?,
    externalSharedText: SharedTextImport?,
    onExternalImportUriConsumed: (Uri) -> Unit,
    onExternalArticleUrlConsumed: (String) -> Unit,
    onExternalSharedTextConsumed: (SharedTextImport) -> Unit,
    messageController: KairoUserMessageController,
): ImportCoordinator {
    val importViewModel: ImportCoordinatorViewModel =
        viewModel(factory = ImportCoordinatorViewModel.factory(container))
    val importState by importViewModel.state.collectAsState()
    val openBookLabel = stringResource(R.string.action_open_book)

    importViewModel.pendingArticle?.let { result ->
        AlertDialog(
            onDismissRequest = { importViewModel.pendingArticle = null },
            title = { Text(stringResource(R.string.article_refresh_title)) },
            text = { Text(stringResource(R.string.article_refresh_message, result.book.title)) },
            confirmButton = {
                TextButton(onClick = { importViewModel.resolveArticle(refresh = true) }) {
                    Text(stringResource(R.string.article_refresh))
                }
            },
            dismissButton = {
                TextButton(onClick = { importViewModel.resolveArticle(refresh = false) }) { Text(openBookLabel) }
            },
        )
    }

    LaunchedEffect(importViewModel, navController, messageController, openBookLabel) {
        importViewModel.events.collectLatest { event ->
            when (event) {
                is ImportCoordinatorEvent.OpenReader -> {
                    if (event.prompt != null) {
                        val result = messageController.showAction(event.prompt, openBookLabel, SnackbarDuration.Long)
                        if (result != SnackbarResult.ActionPerformed) return@collectLatest
                    }
                    navController.navigate(KairoRoutes.reader(event.bookId)) {
                        launchSingleTop = true
                    }
                }

                is ImportCoordinatorEvent.UserMessage ->
                    messageController.show(event.message, event.duration)
            }
        }
    }

    LaunchedEffect(externalImportUri, importState.isImporting) {
        val uri = externalImportUri ?: return@LaunchedEffect
        if (importState.isImporting) return@LaunchedEffect
        val accepted = importViewModel.importFile(uri)
        if (!accepted) return@LaunchedEffect
        navController.navigate(KairoRoutes.LIBRARY) {
            popUpTo(KairoRoutes.LIBRARY) { inclusive = false }
            launchSingleTop = true
        }
        onExternalImportUriConsumed(uri)
    }

    LaunchedEffect(externalArticleUrl, importState.isImporting) {
        val url = externalArticleUrl ?: return@LaunchedEffect
        if (importState.isImporting) return@LaunchedEffect
        val accepted = importViewModel.importUrl(url)
        if (!accepted) return@LaunchedEffect
        navController.navigate(KairoRoutes.LIBRARY) {
            popUpTo(KairoRoutes.LIBRARY) { inclusive = false }
            launchSingleTop = true
        }
        onExternalArticleUrlConsumed(url)
    }

    LaunchedEffect(externalSharedText, importState.isImporting) {
        val sharedText = externalSharedText ?: return@LaunchedEffect
        if (importState.isImporting) return@LaunchedEffect
        val request =
            TextImportRequest(
                content = sharedText.content,
                title =
                sharedText.title
                    ?.takeIf(String::isNotBlank)
                    ?: ContextCompat.getString(container, R.string.library_text_default_title),
            )
        val accepted = importViewModel.importText(request)
        if (!accepted) return@LaunchedEffect
        navController.navigate(KairoRoutes.LIBRARY) {
            popUpTo(KairoRoutes.LIBRARY) { inclusive = false }
            launchSingleTop = true
        }
        onExternalSharedTextConsumed(sharedText)
    }

    return ImportCoordinator(
        state = importState,
        importFile = { uri -> importViewModel.importFile(uri) },
        importUrl = { url -> importViewModel.importUrl(url) },
        importText = { request -> importViewModel.importText(request) },
    )
}

internal sealed interface ImportCoordinatorEvent {
    data class UserMessage(val message: String, val duration: SnackbarDuration,) : ImportCoordinatorEvent

    data class OpenReader(val bookId: String, val prompt: String? = null) : ImportCoordinatorEvent
}

internal class ImportCoordinatorViewModel(
    private val container: KairoApplication,
    private val lookupFileName: (Uri) -> String? = { resolveImportFileName(container, it) },
) : ViewModel() {
    private val _state = MutableStateFlow(ImportUiState())
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    private val _events = Channel<ImportCoordinatorEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    var pendingArticle by mutableStateOf<BookImportResult?>(null)

    fun resolveArticle(refresh: Boolean) {
        val article = pendingArticle ?: return
        pendingArticle = null
        if (refresh) {
            handleImport(
                article.book.title,
                openReaderOnSuccess = true,
                refreshing = true,
                importBook = requireNotNull(article.refreshArticle),
            )
        } else {
            emitEvent(ImportCoordinatorEvent.OpenReader(article.book.id.value))
        }
    }

    fun importFile(uri: Uri): Boolean =
        handleImport {
            val displayName = lookupFileName(uri)
            currentCoroutineContext().ensureActive()
            _state.update { it.copy(fileName = displayName) }
            container.libraryRepository.import(uri, displayName)
        }

    fun importUrl(rawUrl: String): Boolean =
        handleImport(displayName = resolveImportUrlName(rawUrl), openReaderOnSuccess = true) {
            container.libraryRepository.importUrl(rawUrl)
        }

    fun importText(request: TextImportRequest): Boolean =
        handleImport(displayName = request.title?.takeIf(String::isNotBlank), openReaderOnSuccess = true) {
            container.libraryRepository.importText(request)
        }

    private fun handleImport(
        displayName: String? = null,
        openReaderOnSuccess: Boolean = false,
        refreshing: Boolean = false,
        importBook: suspend () -> BookImportResult,
    ): Boolean {
        if (_state.value.isImporting) return false
        pendingArticle = null
        _state.value =
            ImportUiState(
                isImporting = true,
                progress = 0f,
                fileName = displayName,
            )
        viewModelScope.launch {
            val result = try {
                importWithProgress(importBook)
            } finally {
                _state.value = ImportUiState()
            }
            val resources = ContextCompat.getContextForLanguage(container).resources
            result.onSuccess { importResult ->
                val book = importResult.book
                if (importResult.refreshArticle != null) {
                    pendingArticle = importResult
                    return@onSuccess
                }
                if (importResult.alreadyImported) {
                    val message = resources.getString(R.string.toast_import_duplicate_detail, book.title)
                    if (openReaderOnSuccess) {
                        emitEvent(ImportCoordinatorEvent.UserMessage(message, SnackbarDuration.Long))
                    } else {
                        emitEvent(ImportCoordinatorEvent.OpenReader(book.id.value, prompt = message))
                    }
                } else if (!refreshing) {
                    val chapterCount = book.chapters.count { it.isLinear }
                    val message =
                        resources.getQuantityString(
                            R.plurals.toast_imported_with_chapter_count,
                            chapterCount,
                            book.title,
                            chapterCount,
                        )
                    emitEvent(ImportCoordinatorEvent.UserMessage(message, SnackbarDuration.Short))
                }
                if (openReaderOnSuccess) emitEvent(ImportCoordinatorEvent.OpenReader(book.id.value))
            }
            result.onFailure { error ->
                emitEvent(
                    ImportCoordinatorEvent.UserMessage(
                        if (refreshing) {
                            resources.getString(R.string.article_refresh_failed)
                        } else {
                            resolveImportFailureMessage(resources, error)
                        },
                        SnackbarDuration.Long,
                    )
                )
            }
        }
        return true
    }

    private suspend fun importWithProgress(
        importBook: suspend () -> BookImportResult,
    ): Result<BookImportResult> = coroutineScope {
        val progressJob = launch {
            driveImportProgress { progress ->
                _state.update { it.copy(progress = progress) }
            }
        }
        try {
            runCatching {
                withContext(container.dispatcherProvider.io) { importBook() }
            }.onFailure { if (it is CancellationException) throw it }
        } finally {
            progressJob.cancel()
        }
    }

    private fun emitEvent(event: ImportCoordinatorEvent) {
        _events.trySend(event)
    }

    companion object {
        fun factory(container: KairoApplication): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (modelClass.isAssignableFrom(ImportCoordinatorViewModel::class.java)) {
                        return ImportCoordinatorViewModel(container) as T
                    }
                    throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
                }
            }
    }
}

private fun resolveImportFileName(
    context: Context,
    uri: Uri,
): String? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && nameIndex >= 0) {
                cursor.getString(nameIndex)
            } else {
                null
            }
        }
    }.getOrNull()

private fun resolveImportUrlName(rawUrl: String): String? =
    runCatching { WebArticleUrl.displayHost(WebArticleUrl.normalize(rawUrl)) }.getOrNull()

internal fun resolveImportFailureMessage(
    resources: Resources,
    error: Throwable,
): String {
    val message =
        when (val root = error.rootCause()) {
            is HttpStatusException ->
                when (root.statusCode) {
                    HTTP_UNAUTHORIZED, HTTP_FORBIDDEN ->
                        resources.getString(R.string.toast_import_failed_blocked)
                    HTTP_NOT_FOUND -> resources.getString(R.string.toast_import_failed_not_found)
                    HTTP_TOO_MANY_REQUESTS ->
                        resources.getString(R.string.toast_import_failed_rate_limited)
                    in 500..599 -> resources.getString(R.string.toast_import_failed_server)
                    else -> resources.getString(R.string.toast_import_failed_detail, "HTTP ${root.statusCode}")
                }
            is ImportSourceTooLargeException ->
                resources.getString(R.string.toast_import_failed_detail, resources.getString(R.string.import_file_size_limit, root.maxMiB))
            is UnknownHostException -> resources.getString(R.string.toast_import_failed_network)
            is SocketTimeoutException -> resources.getString(R.string.toast_import_failed_timeout)
            is SSLException -> resources.getString(R.string.toast_import_failed_secure)
            else ->
                error.message?.takeUnless { resources.configuration.locales[0].language == "ar" }?.let {
                    resources.getString(R.string.toast_import_failed_detail, it)
                } ?: resources.getString(R.string.toast_import_failed_unknown)
        }
    return message
}

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_TOO_MANY_REQUESTS = 429

private fun Throwable.rootCause(): Throwable {
    var current = this
    while (current.cause != null && current.cause !== current) {
        current = current.cause ?: break
    }
    return current
}

private suspend fun driveImportProgress(onUpdate: (Float) -> Unit) {
    var progress = 0f
    while (currentCoroutineContext().isActive && progress < IMPORT_PROGRESS_SLOW_CAP) {
        delay(IMPORT_PROGRESS_UPDATE_MS)
        progress =
            if (progress < IMPORT_PROGRESS_FAST_CAP) {
                (progress + (1f - progress) * IMPORT_PROGRESS_FAST_STEP)
                    .coerceAtMost(IMPORT_PROGRESS_FAST_CAP)
            } else {
                val nextIncrement =
                    ((IMPORT_PROGRESS_SLOW_CAP - progress) * IMPORT_PROGRESS_SLOW_STEP)
                        .coerceAtLeast(IMPORT_PROGRESS_MIN_SLOW_INCREMENT)
                (progress + nextIncrement).coerceAtMost(IMPORT_PROGRESS_SLOW_CAP)
            }
        onUpdate(progress)
    }
}
