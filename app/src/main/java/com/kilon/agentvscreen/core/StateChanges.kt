package com.kilon.agentvscreen.core

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** A source whose mutable records are read through a separate, locked snapshot. */
internal class StateRevision {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    fun changed() = revision.update { it + 1L }
}

/** Timer-only work stays off Main; Android snapshots and Compose state keep their existing dispatchers. */
internal fun refreshPulses(intervalMs: Long): Flow<Unit> = flow {
    while (currentCoroutineContext().isActive) {
        delay(intervalMs)
        emit(Unit)
    }
}.flowOn(Dispatchers.Default)

/**
 * Subscribe before asking for the initial snapshot, so a write during the first read cannot get lost.
 * Synchronous replays from StateFlow are covered by the initial read; actual events from a flow
 * without replay are not dropped. One follow-up read is enough while a snapshot is being read.
 */
internal fun snapshotChanges(sources: List<Flow<*>>, fallbackMs: Long? = null): Flow<Unit> = channelFlow {
    val seeded = AtomicBoolean(false)
    for (source in sources) launch(start = CoroutineStart.UNDISPATCHED) {
        source.collect { if (seeded.get()) trySend(Unit) }
    }
    seeded.set(true)
    trySend(Unit)
    if (fallbackMs != null) refreshPulses(fallbackMs).collect { trySend(Unit) }
}.conflate()
