package com.songguomusic.app.data.prefs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The sheet and the retained stage have separate ViewModels but must see the same drag. */
internal class EmilySettingsEditor(
    stored: Flow<EmilyVisualSettings>,
    private val save: suspend (EmilyVisualSettings) -> Unit,
) {
    private class Edit(val value: EmilyVisualSettings, val written: Boolean = false)
    private val pending = MutableStateFlow<Edit?>(null)
    private val comparison = MutableStateFlow<EmilyVisualSettings?>(null)
    private var write: Job? = null

    // A write can finish before DataStore delivers the matching value. Never show an old
    // acknowledgement, even when the user returns to the same value during a later drag.
    val settings = combine(stored, pending) { saved, current ->
        if (current != null && current.written && saved == current.value) {
            pending.compareAndSet(current, null)
        }
        current?.value ?: saved
    }.distinctUntilChanged()

    // Holding Compare changes only the projected picture. The sheet, storage, the shared
    // translation preference and the playback session all keep the edited value.
    val displayed = combine(settings, comparison) { value, before -> before ?: value }.distinctUntilChanged()

    fun compare(before: EmilyVisualSettings?) { comparison.value = before }

    fun edit(scope: CoroutineScope, next: EmilyVisualSettings) {
        val request = Edit(next.normalized())
        pending.value = request
        write?.cancel()
        write = scope.launch {
            delay(120L)
            save(request.value)
            pending.compareAndSet(request, Edit(request.value, written = true))
        }.also { job ->
            job.invokeOnCompletion { cause ->
                if (cause != null) pending.compareAndSet(request, null)
            }
        }
    }
}
