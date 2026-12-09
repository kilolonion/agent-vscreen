package com.kilon.agentvscreen.ui

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.kilon.agentvscreen.core.snapshotChanges
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

internal val LocalOemRefresh = staticCompositionLocalOf<Flow<Unit>?> { null }
internal val LocalUiVisible = staticCompositionLocalOf { true }

internal const val OEM_REFRESH_MS = 30_000L

/** Composed neighbours of the pager and the screen below a pushed page are not visible observers. */
@Composable
internal fun ObserveUiUpdates(
    vararg keys: Any?,
    enabled: Boolean = true,
    fallbackMs: Long? = OEM_REFRESH_MS,
    sources: List<Flow<*>> = emptyList(),
    refresh: suspend () -> Unit,
) {
    val visible = enabled && LocalUiVisible.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val fallback = LocalOemRefresh.current.takeIf { fallbackMs == OEM_REFRESH_MS }
    val currentSources by rememberUpdatedState(sources)
    val currentRefresh by rememberUpdatedState(refresh)
    LaunchedEffect(lifecycle, visible, fallbackMs, fallback, *keys) {
        if (visible) lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val updates = currentSources + listOfNotNull(fallback)
            snapshotChanges(updates, if (fallback == null) fallbackMs else null).collect { currentRefresh() }
        }
    }
}

@Composable
internal fun <T> Flow<T>.collectWhileVisible(initial: T): State<T> {
    val source = this
    val visible = LocalUiVisible.current
    val lifecycle = LocalView.current.findViewTreeLifecycleOwner()?.lifecycle
    val state = remember(source) { mutableStateOf(initial) }
    LaunchedEffect(source, visible, lifecycle) {
        if (visible) lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            source.collect { state.value = it }
        }
    }
    return state
}

/** Preferences callbacks are scoped to the visible collector, including while a preference screen is open. */
internal fun preferenceChanges(prefs: SharedPreferences, vararg keys: String): Flow<Unit> = callbackFlow {
    val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == null || key in keys) trySend(Unit)
    }
    prefs.registerOnSharedPreferenceChangeListener(listener)
    // Resample once after the asynchronous registration, including writes made before it completed.
    trySend(Unit)
    awaitClose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
}.conflate()
