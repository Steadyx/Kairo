package com.kairo.reader.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kairo.reader.core.model.ReadingMomentum
import com.kairo.reader.core.model.ReadingSessionItem
import com.kairo.reader.data.sessions.buildReadingMomentum
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@Composable
internal fun rememberLibraryMomentum(
    sessions: Flow<List<ReadingSessionItem>>,
    resetCutoffAt: Long,
    dispatcher: CoroutineDispatcher,
): ReadingMomentum? {
    val dayKey = rememberCurrentLocalDayKey()
    val summaries = remember(sessions, dayKey, resetCutoffAt, dispatcher) {
        sessions.map { buildReadingMomentum(it, resetCutoffAt = resetCutoffAt) }.flowOn(dispatcher)
    }
    val momentum by summaries.collectAsStateWithLifecycle(initialValue = null)
    return momentum
}
