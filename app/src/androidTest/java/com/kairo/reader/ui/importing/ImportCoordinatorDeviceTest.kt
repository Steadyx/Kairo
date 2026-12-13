package com.kairo.reader.ui.importing

import android.net.Uri
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kairo.reader.KairoApplication
import com.kairo.reader.ui.library.ImportUiState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportCoordinatorDeviceTest {
    @Test
    fun slowFileMetadataDoesNotBlockMainOrQueryRejectedImports() = runBlocking {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KairoApplication
        val queries = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val uri = Uri.parse("content://com.kairo.reader.missing.fixture/unknown.txt")
        val viewModel = ImportCoordinatorViewModel(application) {
            check(Looper.myLooper() != Looper.getMainLooper()) { "File metadata queried on the main thread" }
            queries.incrementAndGet()
            started.countDown()
            check(release.await(10, TimeUnit.SECONDS))
            "Book.txt"
        }
        try {
            withContext(Dispatchers.Main) {
                assertTrue(viewModel.importFile(uri))
                assertTrue(viewModel.state.value.isImporting)
                assertNull(viewModel.state.value.fileName)
                assertFalse(viewModel.importFile(uri))
            }
            assertTrue("Metadata query never started", started.await(5, TimeUnit.SECONDS))
            // A slow provider must not prevent UI progress while the name is pending.
            withTimeout(5_000) { viewModel.state.first { it.isImporting && it.progress > 0f } }
            assertEquals(1, queries.get())
        } finally {
            release.countDown()
        }
        // The missing fixture cannot be opened; the usual error event and idle state should follow.
        val event = withTimeout(10_000) { viewModel.events.first() }
        assertTrue(event is ImportCoordinatorEvent.UserMessage)
        assertEquals(ImportUiState(), viewModel.state.value)
    }

    @Test
    fun cancellationResetsProgressWithoutPublishingAnImportError() = runBlocking {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as KairoApplication
        val uri = Uri.parse("content://com.kairo.reader.missing.fixture/cancelled.txt")
        val viewModel = ImportCoordinatorViewModel(application) { throw CancellationException("cancelled") }
        withContext(Dispatchers.Main) {
            val event = async(start = CoroutineStart.UNDISPATCHED) { viewModel.events.first() }
            try {
                assertTrue(viewModel.importFile(uri))
                withTimeout(5_000) { viewModel.state.first { !it.isImporting } }
                assertEquals(ImportUiState(), viewModel.state.value)
                yield() // Let any buffered failure event reach the collector.
                assertFalse(event.isCompleted)
            } finally {
                event.cancel()
            }
        }
    }
}
