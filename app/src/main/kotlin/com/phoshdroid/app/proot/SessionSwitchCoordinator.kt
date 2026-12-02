package com.phoshdroid.app.proot

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** A named process handle to stop off the main thread. */
data class NamedStoppable(
    val name: String,
    val process: Stoppable,
)

/**
 * Serialises stopping one session's processes before the next session starts, off the main thread
 * and without polling (`Thread.sleep`).
 *
 * Each transition (`stop` or `switchTo`) advances a monotonic generation counter so stale exit
 * callbacks and superseded starts become no-ops. A process-scoped instance lets a new
 * `ProotService` or an activity waiting on [awaitStopped] observe a stop that is still finishing
 * from an earlier service lifecycle.
 */
class SessionSwitchCoordinator(
    private val termWaitMs: Long = DEFAULT_STOP_WAIT_MS,
    private val killWaitMs: Long = DEFAULT_STOP_WAIT_MS,
    private val dispatchToMain: (() -> Unit) -> Unit,
    private val onStopOutcome: (NamedStoppable, StopOutcome) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private var generation: Long = 0L
    private var activeStopFuture: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)
    private val pendingStopRequests: MutableList<CompletableFuture<Unit>> = mutableListOf()

    /** Current generation token; monitor threads ignore exits once this advances. */
    fun currentGeneration(): Long = synchronized(lock) { generation }

    fun isCurrent(gen: Long): Boolean = synchronized(lock) { generation == gen }

    /** True while an explicit stop request or an async process stop has not yet finished. */
    fun isStopping(): Boolean =
        synchronized(lock) {
            !activeStopFuture.isDone || pendingStopRequests.any { !it.isDone }
        }

    /**
     * Records that a caller has dispatched an asynchronous stop intent (e.g. `ACTION_STOP`) before
     * `ProotService.onStartCommand` has received it. [awaitStopped] waits until the service drains
     * this request AND every process stopped by that call has exited.
     */
    fun beginStopRequest(): CompletableFuture<Unit> =
        synchronized(lock) {
            val req = CompletableFuture<Unit>()
            pendingStopRequests.add(req)
            req
        }

    /** Cancels a single request token if dispatching the stop intent itself failed. */
    fun cancelStopRequest(token: CompletableFuture<Unit>) {
        synchronized(lock) {
            pendingStopRequests.remove(token)
        }
        token.complete(Unit)
    }

    /**
     * Resolves any pending stop requests when no processes remain (e.g. the guest already exited
     * on its own before `ACTION_STOP` arrived).
     */
    fun completeIdleStopRequests() {
        val toComplete: List<CompletableFuture<Unit>>
        val waitOn: CompletableFuture<Unit>
        synchronized(lock) {
            if (pendingStopRequests.isEmpty()) return
            toComplete = pendingStopRequests.toList()
            pendingStopRequests.clear()
            waitOn = activeStopFuture
        }
        if (waitOn.isDone) {
            toComplete.forEach { it.complete(Unit) }
        } else {
            waitOn.whenComplete { _, _ -> toComplete.forEach { it.complete(Unit) } }
        }
    }

    /**
     * Stops [processes] off the main thread and invalidates any pending [switchTo] callback.
     * Returns the new generation token.
     */
    fun stop(processes: List<NamedStoppable>): Long {
        val toLink: List<CompletableFuture<Unit>>
        val waitOn: CompletableFuture<Unit>
        val gen: Long
        synchronized(lock) {
            gen = ++generation
            if (processes.isNotEmpty()) {
                val batch = startStopBatch(processes)
                activeStopFuture = chain(activeStopFuture, batch)
            }
            toLink = pendingStopRequests.toList()
            pendingStopRequests.clear()
            waitOn = activeStopFuture
        }
        if (toLink.isNotEmpty()) {
            if (waitOn.isDone) {
                toLink.forEach { it.complete(Unit) }
            } else {
                waitOn.whenComplete { _, _ -> toLink.forEach { it.complete(Unit) } }
            }
        }
        return gen
    }

    /**
     * Stops [oldProcesses] (if any) off the main thread, waits for them and for any already-in-flight
     * stop to finish, and only then invokes [onReadyToStart] on the main thread — provided no newer
     * [stop] or [switchTo] superseded this generation in the meantime.
     *
     * When nothing is currently stopping and [oldProcesses] is empty, [onReadyToStart] runs
     * immediately on the caller thread so cold starts pay zero extra latency.
     */
    fun switchTo(
        oldProcesses: List<NamedStoppable>,
        onReadyToStart: (generation: Long) -> Unit,
    ): Long {
        val gen: Long
        val waitOn: CompletableFuture<Unit>
        val toLink: List<CompletableFuture<Unit>>
        synchronized(lock) {
            gen = ++generation
            if (oldProcesses.isNotEmpty()) {
                val batch = startStopBatch(oldProcesses)
                activeStopFuture = chain(activeStopFuture, batch)
            }
            waitOn = activeStopFuture
            toLink = pendingStopRequests.toList()
            pendingStopRequests.clear()
        }
        if (toLink.isNotEmpty()) {
            if (waitOn.isDone) {
                toLink.forEach { it.complete(Unit) }
            } else {
                waitOn.whenComplete { _, _ -> toLink.forEach { it.complete(Unit) } }
            }
        }
        if (waitOn.isDone) {
            if (isCurrent(gen)) onReadyToStart(gen)
        } else {
            waitOn.whenComplete { _, _ ->
                dispatchToMain {
                    if (isCurrent(gen)) onReadyToStart(gen)
                }
            }
        }
        return gen
    }

    /**
     * Blocks the calling background thread (never the main thread) until every in-flight stop and
     * pending stop request has completed, or [timeoutMs] elapses. Uses future waiting, no polling.
     */
    fun awaitStopped(timeoutMs: Long): Boolean {
        val futures: List<CompletableFuture<Unit>> =
            synchronized(lock) {
                buildList {
                    if (!activeStopFuture.isDone) add(activeStopFuture)
                    pendingStopRequests.filterTo(this) { !it.isDone }
                }
            }
        if (futures.isEmpty()) return true
        val combined = CompletableFuture.allOf(*futures.toTypedArray())
        return try {
            combined.get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        } catch (_: TimeoutException) {
            false
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun startStopBatch(processes: List<NamedStoppable>): CompletableFuture<Unit> {
        val batch = CompletableFuture<Unit>()
        val remaining = AtomicInteger(processes.size)
        for (item in processes) {
            ProcessStop.stopAsync(item.name, item.process, termWaitMs, killWaitMs) { outcome ->
                try {
                    onStopOutcome(item, outcome)
                } finally {
                    if (remaining.decrementAndGet() == 0) {
                        batch.complete(Unit)
                    }
                }
            }
        }
        return batch
    }

    private fun chain(
        first: CompletableFuture<Unit>,
        second: CompletableFuture<Unit>,
    ): CompletableFuture<Unit> =
        if (first.isDone) {
            second
        } else {
            CompletableFuture.allOf(first, second).thenApply { }
        }

    companion object {
        const val DEFAULT_STOP_WAIT_MS = 3_000L
    }
}
