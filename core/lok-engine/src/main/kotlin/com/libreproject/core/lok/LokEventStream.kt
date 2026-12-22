package com.libreproject.core.lok

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription

/**
 * The engine's callbacks as a stream. Emitting never waits for a slow collector (the LOK thread must
 * not block), so the oldest events go when one falls [BUFFER_CAPACITY] behind. Each event carries a
 * sequence number: a collector that sees a gap gets [resync] instead, because a lost tile
 * invalidation would otherwise leave old content on screen for good.
 */
internal class LokEventStream(
    private val resync: () -> List<LokCallbackEvent>,
) {
    private class SequencedEvent(val sequence: Long, val event: LokCallbackEvent)

    private val emitLock = Any()
    private var nextSequence = 0L
    private val sequenced = MutableSharedFlow<SequencedEvent>(
        replay = 0,
        extraBufferCapacity = BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val events: Flow<LokCallbackEvent> = flow {
        // Baseline taken once subscribed: events numbered below it may still arrive (emitted while
        // subscribing) and are no gap; one numbered above the next expected means some were dropped.
        var lastSequence = -1L
        sequenced
            .onSubscription { lastSequence = synchronized(emitLock) { nextSequence } - 1 }
            .collect { next ->
                if (next.sequence > lastSequence + 1) {
                    resync().forEach { emit(it) }
                }
                lastSequence = maxOf(lastSequence, next.sequence)
                emit(next.event)
            }
    }

    fun emit(event: LokCallbackEvent) {
        synchronized(emitLock) {
            sequenced.tryEmit(SequencedEvent(nextSequence++, event))
        }
    }

    private companion object {
        const val BUFFER_CAPACITY = 512
    }
}
