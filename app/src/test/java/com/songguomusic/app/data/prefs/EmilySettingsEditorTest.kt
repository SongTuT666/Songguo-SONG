package com.songguomusic.app.data.prefs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmilySettingsEditorTest {
    private val original = EmilyVisualSettings(stageMode = "sections", pointScale = .86f)
    private val edited = original.copy(pointScale = 1.48f)

    @Test fun dragIsLiveBeforeSaveAndCompareOnlyProjectsToTheStage() = runBlocking {
        val stored = MutableStateFlow(original)
        val saved = CompletableDeferred<EmilyVisualSettings>()
        val writes = mutableListOf<EmilyVisualSettings>()
        val editor = EmilySettingsEditor(stored) {
            writes += it
            saved.complete(it)
        }
        withTimeout(4_000L) {
            assertEquals(original, editor.displayed.first())
            repeat(30) { editor.edit(this, original.copy(pointScale = .96f + it * .01f)) }
            editor.edit(this, edited)
            assertEquals(edited, editor.displayed.first())
            assertEquals(original, stored.value)
            editor.compare(original)
            assertEquals(original, editor.displayed.first())
            assertEquals(edited, editor.settings.first())
            assertEquals(edited, saved.await())
            assertEquals(edited, editor.settings.first())
            editor.compare(null)
            assertEquals(edited, editor.displayed.first())
            stored.value = edited
            assertEquals(edited, editor.displayed.first())
            assertEquals(listOf(edited), writes)
        }
    }

    @Test fun staleWriteAcknowledgementCannotMoveTheControlsBackwards() = runBlocking {
        val stored = MutableStateFlow(original)
        val previous = original.copy(pointScale = 1.15f)
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        val editor = EmilySettingsEditor(stored) {
            if (it == previous) first.complete(Unit) else second.complete(Unit)
        }
        withTimeout(4_000L) {
            val frames = mutableListOf<EmilyVisualSettings>()
            val watch = launch { editor.displayed.collect { frames += it } }
            editor.edit(this, previous)
            first.await()
            editor.edit(this, edited)
            editor.displayed.first { it == edited }
            stored.value = previous
            second.await()
            assertEquals(edited, editor.settings.first())
            stored.value = edited
            assertEquals(edited, editor.settings.first())
            stored.value = original
            editor.displayed.first { it == original }
            watch.cancelAndJoin()
            val at = frames.indexOf(edited)
            assertTrue(at >= 0)
            assertTrue(previous !in frames.drop(at))
        }
    }

    @Test fun cancelledOwnerCannotLeaveAnUnsavedValuePinnedOnTheStage() = runBlocking {
        val owner = Job()
        val editor = EmilySettingsEditor(MutableStateFlow(original)) { error("edit was cancelled") }
        editor.edit(CoroutineScope(coroutineContext + owner), edited)
        owner.cancelAndJoin()
        assertEquals(original, editor.displayed.first())
    }
}
