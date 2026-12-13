package com.kairo.reader.ui.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.structuralEqualityPolicy
import com.kairo.reader.core.model.SavedTheme
import com.kairo.reader.core.model.ThemeDesign
import com.kairo.reader.core.model.decodeThemeDesign
import com.kairo.reader.data.preferences.ThemeLibraryCodec
import com.kairo.reader.ui.theme.materialColorScheme
import org.json.JSONObject

internal data class ThemeStudioDraft(val design: ThemeDesign, val saved: List<SavedTheme>) {
    fun encode(): String = JSONObject().apply {
        put("design", design.encode())
        put("saved", ThemeLibraryCodec.encode(saved))
    }.toString()
}

@Stable
internal class ThemeStudioState(
    initial: ThemeStudioDraft,
    previous: List<ThemeStudioDraft> = emptyList(),
    initialRevision: Int = 0,
    undone: List<ThemeStudioDraft> = emptyList(),
) {
    var draft by mutableStateOf(initial)
        private set
    var revision by mutableIntStateOf(initialRevision)
        private set
    var locked by mutableStateOf(false)
    private val history = mutableStateListOf<ThemeStudioDraft>().apply { addAll(previous.takeLast(MAX_UNDO)) }
    private val future = mutableStateListOf<ThemeStudioDraft>().apply { addAll(undone.takeLast(MAX_UNDO)) }

    // Keep app-wide theme and editor controls stable while the live preview follows the gesture.
    private var editStart by mutableStateOf<ThemeStudioDraft?>(null)
    val settledDraft by derivedStateOf(structuralEqualityPolicy()) { editStart ?: draft }
    val previewScheme by derivedStateOf { draft.design.theme.materialColorScheme(draft.design.custom) }
    private var recordedEdit = false
    val canUndo: Boolean get() = history.isNotEmpty() && !locked
    val canRedo: Boolean get() = future.isNotEmpty() && !locked

    fun beginEdit() {
        if (editStart == null) editStart = draft
    }
    fun endEdit() {
        editStart = null
        recordedEdit = false
    }

    fun change(next: ThemeStudioDraft, resetEditor: Boolean = false) {
        if (recordedEdit && !resetEditor) {
            if (!locked) draft = next
            return
        }
        Snapshot.withMutableSnapshot {
            if (locked) return@withMutableSnapshot
            if (next == draft) {
                if (resetEditor) {
                    endEdit()
                    revision++
                }
                return@withMutableSnapshot
            }
            future.clear()
            if (!recordedEdit) {
                if (history.size == MAX_UNDO) history.removeAt(0)
                history.add(draft)
            }
            recordedEdit = editStart != null
            draft = next
            if (resetEditor) {
                endEdit()
                revision++
            }
        }
    }

    fun design(next: ThemeDesign, resetEditor: Boolean = false) = change(draft.copy(design = next), resetEditor)

    fun undo() = move(history, future)
    fun redo() = move(future, history)

    private fun move(from: MutableList<ThemeStudioDraft>, to: MutableList<ThemeStudioDraft>) {
        Snapshot.withMutableSnapshot {
            if (locked || from.isEmpty()) return@withMutableSnapshot
            to.add(draft)
            draft = from.removeAt(from.lastIndex)
            endEdit()
            revision++
        }
    }

    /** Also clears incomplete local colour input, even if the persisted draft did not change. */
    fun reset(next: ThemeStudioDraft) {
        Snapshot.withMutableSnapshot {
            if (locked) return@withMutableSnapshot
            change(next)
            endEdit()
            revision++
        }
    }

    companion object {
        val Saver = listSaver<ThemeStudioState, String>(
            save = {
                listOf(it.revision.toString(), it.draft.encode()) + it.history.map(ThemeStudioDraft::encode) +
                    "" + it.future.map(ThemeStudioDraft::encode)
            },
            restore = { saved ->
                val revision = saved.firstOrNull()?.toIntOrNull() ?: 0
                val entries = saved.drop(2)
                val history = entries.takeWhile { it.isNotEmpty() }.mapNotNull(::decodeDraft)
                val future = entries.dropWhile { it.isNotEmpty() }.drop(1).mapNotNull(::decodeDraft)
                saved.getOrNull(1)?.let(::decodeDraft)?.let { ThemeStudioState(it, history, revision, future) }
            },
        )
    }
}

private fun decodeDraft(raw: String): ThemeStudioDraft? = runCatching {
    val obj = JSONObject(raw)
    val design = decodeThemeDesign(obj.getString("design")) ?: return null
    ThemeStudioDraft(design, ThemeLibraryCodec.decode(obj.optString("saved")))
}.getOrNull()

private const val MAX_UNDO = 16
