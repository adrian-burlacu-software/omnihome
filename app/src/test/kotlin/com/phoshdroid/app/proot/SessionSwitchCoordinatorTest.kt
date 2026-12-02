package com.phoshdroid.app.proot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class SessionSwitchCoordinatorTest {
    /** A stoppable whose exit is released explicitly via [releaseExit], with no polling or sleep. */
    private class GatedStoppable(
        private val label: String,
        private val events: MutableList<String>,
    ) : Stoppable {
        private val termReceived = CountDownLatch(1)
        private val exited = CountDownLatch(1)

        override val isAlive: Boolean get() = exited.count > 0

        override fun destroy() {
            events += "$label:TERM"
            termReceived.countDown()
        }

        override fun destroyForcibly() {
            events += "$label:KILL"
            exited.countDown()
        }

        override fun waitFor(ms: Long): Boolean = exited.await(ms, TimeUnit.MILLISECONDS)

        fun awaitTerm(timeoutMs: Long = 2_000L): Boolean = termReceived.await(timeoutMs, TimeUnit.MILLISECONDS)

        fun releaseExit() {
            events += "$label:EXITED"
            exited.countDown()
        }
    }

    @Test
    fun `starts immediately when no previous process is running or stopping`() {
        val started = AtomicBoolean(false)
        val dispatched = AtomicBoolean(false)
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 500,
                killWaitMs = 500,
                dispatchToMain = { block ->
                    dispatched.set(true)
                    block()
                },
            )

        val gen =
            coordinator.switchTo(emptyList()) { callbackGen ->
                assertTrue(coordinator.isCurrent(callbackGen))
                started.set(true)
            }

        assertTrue(started.get())
        assertFalse(dispatched.get(), "cold start should run synchronously without an extra hop")
        assertTrue(coordinator.isCurrent(gen))
        assertFalse(coordinator.isStopping())
    }

    @Test
    fun `waits for old guest and broker processes to exit off the caller thread before starting replacement`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val oldGuest = GatedStoppable("guest", events)
        val oldBroker = GatedStoppable("broker", events)
        val startedLatch = CountDownLatch(1)
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 3_000,
                killWaitMs = 500,
                dispatchToMain = { block -> block() },
            )

        val t0 = System.nanoTime()
        val gen =
            coordinator.switchTo(
                listOf(
                    NamedStoppable("GuestStop", oldGuest),
                    NamedStoppable("BrokerStop", oldBroker),
                ),
            ) { callbackGen ->
                events += "replacement:START:$callbackGen"
                startedLatch.countDown()
            }
        val switchReturnMs = (System.nanoTime() - t0) / 1_000_000

        assertTrue(switchReturnMs < 200, "switchTo blocked caller for $switchReturnMs ms")
        assertTrue(oldGuest.awaitTerm(), "guest should receive SIGTERM")
        assertTrue(oldBroker.awaitTerm(), "broker should receive SIGTERM")
        assertTrue(coordinator.isStopping())
        assertFalse(startedLatch.await(50, TimeUnit.MILLISECONDS), "must not start while old processes are alive")

        oldGuest.releaseExit()
        assertFalse(startedLatch.await(50, TimeUnit.MILLISECONDS), "must wait for broker exit too")

        oldBroker.releaseExit()
        assertTrue(startedLatch.await(2, TimeUnit.SECONDS), "replacement should start once both processes exit")
        assertFalse(coordinator.isStopping())
        assertTrue(coordinator.isCurrent(gen))

        val startIdx = events.indexOf("replacement:START:$gen")
        assertTrue(startIdx > events.indexOf("guest:EXITED"), "start must follow guest exit: $events")
        assertTrue(startIdx > events.indexOf("broker:EXITED"), "start must follow broker exit: $events")
    }

    @Test
    fun `stop arriving during a pending switch cancels the replacement start`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val oldGuest = GatedStoppable("guest", events)
        val started = AtomicBoolean(false)
        val dispatchDone = CountDownLatch(1)
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 3_000,
                killWaitMs = 500,
                dispatchToMain = { block ->
                    block()
                    dispatchDone.countDown()
                },
            )

        val switchGen =
            coordinator.switchTo(listOf(NamedStoppable("GuestStop", oldGuest))) {
                started.set(true)
            }
        assertTrue(oldGuest.awaitTerm())

        val stopGen = coordinator.stop(emptyList())
        assertFalse(coordinator.isCurrent(switchGen))
        assertTrue(coordinator.isCurrent(stopGen))

        oldGuest.releaseExit()
        assertTrue(dispatchDone.await(2, TimeUnit.SECONDS))
        assertFalse(started.get(), "cancelled replacement must not start after stop()")
        assertTrue(coordinator.awaitStopped(2_000))
    }

    @Test
    fun `newer switch supersedes an earlier pending switch while still waiting for old exit`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val oldGuest = GatedStoppable("guest", events)
        val firstStarted = AtomicInteger(0)
        val secondStarted = AtomicInteger(0)
        val secondDone = CountDownLatch(1)
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 3_000,
                killWaitMs = 500,
                dispatchToMain = { block -> block() },
            )

        val firstGen =
            coordinator.switchTo(listOf(NamedStoppable("GuestStop", oldGuest))) {
                firstStarted.incrementAndGet()
            }
        assertTrue(oldGuest.awaitTerm())

        val secondGen =
            coordinator.switchTo(emptyList()) {
                secondStarted.incrementAndGet()
                secondDone.countDown()
            }
        assertFalse(coordinator.isCurrent(firstGen))
        assertTrue(coordinator.isCurrent(secondGen))
        assertFalse(secondDone.await(50, TimeUnit.MILLISECONDS), "second switch must still wait for old guest exit")

        oldGuest.releaseExit()
        assertTrue(secondDone.await(2, TimeUnit.SECONDS))
        assertEquals(0, firstStarted.get(), "superseded switch must not start")
        assertEquals(1, secondStarted.get(), "latest switch must start once")
    }

    @Test
    fun `awaitStopped waits across beginStopRequest and stop until the process exits`() {
        val events = Collections.synchronizedList(mutableListOf<String>())
        val running = GatedStoppable("ai", events)
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 3_000,
                killWaitMs = 500,
                dispatchToMain = { block -> block() },
            )

        coordinator.beginStopRequest()
        assertTrue(coordinator.isStopping())

        val waitResult = AtomicBoolean(false)
        val waiterFinished = CountDownLatch(1)
        val waiter =
            Thread {
                waitResult.set(coordinator.awaitStopped(3_000))
                waiterFinished.countDown()
            }.apply { start() }

        // Even before ProotService.onStartCommand(ACTION_STOP) runs, awaitStopped keeps waiting.
        assertFalse(waiterFinished.await(50, TimeUnit.MILLISECONDS))

        // Service handles ACTION_STOP and hands the process to coordinator.stop().
        coordinator.stop(listOf(NamedStoppable("GuestStop", running)))
        assertTrue(running.awaitTerm())
        assertFalse(waiterFinished.await(50, TimeUnit.MILLISECONDS), "must keep waiting while process is alive")

        running.releaseExit()
        assertTrue(waiterFinished.await(2, TimeUnit.SECONDS))
        waiter.join(2_000)
        assertTrue(waitResult.get())
        assertFalse(coordinator.isStopping())
    }

    @Test
    fun `cancelStopRequest unblocks awaitStopped if stop delivery fails`() {
        val coordinator =
            SessionSwitchCoordinator(
                termWaitMs = 500,
                killWaitMs = 500,
                dispatchToMain = { block -> block() },
            )

        val token = coordinator.beginStopRequest()
        assertTrue(coordinator.isStopping())

        coordinator.cancelStopRequest(token)
        assertFalse(coordinator.isStopping())
        assertTrue(coordinator.awaitStopped(500))
    }
}
