package com.phoshdroid.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CatalogRefreshGateTest {
    @Test fun `cached resume keeps a pending Android scan after an interrupted package removal`() {
        val gate = CatalogRefreshGate()
        val initial = gate.request(refreshAndroid = false)
        assertTrue(initial.refreshAndroid)
        gate.complete(initial)

        // Normal resume with no package changes uses the cached list.
        val cached = gate.request(refreshAndroid = false)
        assertFalse(cached.refreshAndroid)
        gate.complete(cached)

        // Package removal queues a full scan; an intervening resume cancels it before completion.
        val removal = gate.request(refreshAndroid = true)
        assertTrue(removal.refreshAndroid)
        val resumeAfterCancel = gate.request(refreshAndroid = false)
        assertTrue(resumeAfterCancel.refreshAndroid)
        assertEquals(removal.generation, resumeAfterCancel.generation)

        // Completing the surviving full scan satisfies the pending package change.
        gate.complete(resumeAfterCancel)
        assertFalse(gate.request(refreshAndroid = false).refreshAndroid)
    }

    @Test fun `a stale scan completion never clears a newer package callback`() {
        val gate = CatalogRefreshGate()
        gate.complete(gate.request(refreshAndroid = false))

        val first = gate.request(refreshAndroid = true)
        val second = gate.request(refreshAndroid = true)
        gate.complete(first)
        assertTrue(gate.request(refreshAndroid = false).refreshAndroid)

        gate.complete(second)
        assertFalse(gate.request(refreshAndroid = false).refreshAndroid)
    }

    @Test fun `cancelling an in-flight uninstall reload on resume still observes the removed app`() = runBlocking {
        val gate = CatalogRefreshGate()
        val worker = Dispatchers.IO.limitedParallelism(1)
        val installed = mutableListOf("alpha", "removed-app", "beta")
        var cachedPhone = listOf<String>()
        var visibleItems = listOf<String>()
        val workerBlocked = CompletableDeferred<Unit>()
        val releaseWorker = CompletableDeferred<Unit>()
        var blockNext = false

        fun readCatalog(refreshAndroid: Boolean): List<String> {
            if (blockNext) {
                blockNext = false
                workerBlocked.complete(Unit)
                runBlocking { releaseWorker.await() }
            }
            if (refreshAndroid || cachedPhone.isEmpty()) {
                cachedPhone = installed.toList()
            }
            return cachedPhone
        }

        // Initial scan populates the cache.
        val first = gate.request(false)
        visibleItems = withContext(worker) { readCatalog(first.refreshAndroid) }
        gate.complete(first)
        assertEquals(listOf("alpha", "removed-app", "beta"), visibleItems)

        // Hold the catalog worker busy while an uninstall callback fires, then resume cancels it.
        var activeJob: Job? = null
        fun reload(phone: Boolean): Job {
            val ticket = gate.request(phone)
            activeJob?.cancel()
            val job = launch {
                val scanned = withContext(worker) { readCatalog(ticket.refreshAndroid) }
                gate.complete(ticket)
                visibleItems = scanned
            }
            activeJob = job
            return job
        }

        blockNext = true
        val busyResume = reload(false)
        withTimeout(5_000) { workerBlocked.await() }

        // App is uninstalled while Home resumes; removal requests full scan, resume cancels it with false.
        installed.remove("removed-app")
        reload(true)
        val survivingResume = reload(false)
        releaseWorker.complete(Unit)
        withTimeout(5_000) {
            busyResume.join()
            survivingResume.join()
        }

        assertEquals(listOf("alpha", "beta"), visibleItems)
        assertFalse(gate.request(false).refreshAndroid)
    }
}
