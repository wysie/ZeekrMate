package com.openzeekr.app.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Coalesces concurrent in-flight calls for the same key so parallel cold-start readers share
 * one network round-trip. One caller cancelling never aborts the shared call for sibling waiters;
 * the underlying work cancels only when the last waiter leaves.
 */
internal class SingleFlight<K : Any, V> {
    private class Entry<V>(
        val result: CompletableDeferred<Result<V>> = CompletableDeferred(),
        var waiters: Int = 0,
        var job: Job? = null,
    )

    private val lock = Any()
    private val inflight = HashMap<K, Entry<V>>()

    suspend fun run(key: K, block: suspend () -> V): V {
        currentCoroutineContext().ensureActive()
        var owner = false
        val entry = synchronized(lock) {
            inflight[key]?.also { it.waiters++ } ?: Entry<V>(waiters = 1).also {
                inflight[key] = it
                owner = true
            }
        }
        if (owner) {
            val ctx = currentCoroutineContext().minusKey(Job)
            val job = CoroutineScope(SupervisorJob() + ctx).launch(start = CoroutineStart.LAZY) {
                val outcome = try {
                    Result.success(block())
                } catch (c: CancellationException) {
                    entry.result.cancel(c)
                    throw c
                } catch (t: Throwable) {
                    Result.failure(t)
                } finally {
                    synchronized(lock) {
                        if (inflight[key] === entry) inflight.remove(key)
                    }
                }
                entry.result.complete(outcome)
            }
            synchronized(lock) { entry.job = job }
            job.start()
        }
        return try {
            entry.result.await().getOrThrow()
        } finally {
            var cancelJob: Job? = null
            synchronized(lock) {
                entry.waiters--
                if (entry.waiters <= 0) {
                    if (inflight[key] === entry) inflight.remove(key)
                    if (!entry.result.isCompleted) cancelJob = entry.job
                }
            }
            cancelJob?.cancel()
        }
    }
}
