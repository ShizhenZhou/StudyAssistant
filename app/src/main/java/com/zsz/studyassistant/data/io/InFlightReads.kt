package com.zsz.studyassistant.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Shares overlapping reads by key. Completed values are never cached across refreshes. */
internal class InFlightReads<K, V> {
    private val pending = mutableMapOf<K, CompletableDeferred<Result<V>>>()

    suspend fun read(key: K, load: suspend () -> V): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            var owner = false
            val flight = synchronized(this) {
                pending[key] ?: CompletableDeferred<Result<V>>().also {
                    pending[key] = it
                    owner = true
                }
            }
            if (!owner) {
                val result = flight.await()
                currentCoroutineContext().ensureActive()
                // A canceled producer must not cancel another screen's still-active read.
                if (result.exceptionOrNull() is CancellationException) continue
                return result.getOrThrow()
            }
            val result = try {
                Result.success(load().also { currentCoroutineContext().ensureActive() })
            } catch (error: Throwable) { Result.failure(error) }
            synchronized(this) { pending.remove(key) }
            flight.complete(result)
            return result.getOrThrow()
        }
    }
}
