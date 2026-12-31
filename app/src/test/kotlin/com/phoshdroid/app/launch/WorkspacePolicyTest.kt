package com.phoshdroid.app.launch

import com.phoshdroid.app.proot.ProotCommandBuilder
import com.phoshdroid.app.proot.RootBrokerAuth
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class WorkspacePolicyTest {
    private val cover = DisplayInfo(0, true, false, false, 1080, 2520, 450, 421.25f, 421.25f)
    private val inner = cover.copy(width = 2256, height = 2504)
    private val monitor = DisplayInfo(2, false, false, true, 1920, 1080, 160)
    private fun status(panel: DisplayInfo, pointer: Boolean = true, keyboard: Boolean = true) =
        DockState.decide(listOf(panel), InputPresence(keyboard, pointer))

    @Test fun `Fold cover keeps the touch layout beyond the old diagonal threshold`() {
        assertTrue(DockState.diagonalInches(cover)!! > 6.5)
        assertTrue(WorkspacePolicy.fold("SM-F976B"))
        assertTrue(WorkspacePolicy.phoneLayout(true, 820))
        assertNull(WorkspacePolicy.target(status(cover), true, 384))
        assertNull(WorkspacePolicy.target(status(cover), true, 820))
    }

    @Test fun `a hinge identifies an unfamiliar fold across both panels`() {
        val fold = WorkspacePolicy.fold("Unlisted model", hasHinge = true)
        assertTrue(fold)
        assertTrue(WorkspacePolicy.phoneLayout(fold, 820))
        assertNull(WorkspacePolicy.target(status(cover), fold, 820))
        assertNull(WorkspacePolicy.target(status(inner, pointer = false), fold, 820))
        assertEquals(DockState.DEFAULT_DISPLAY, WorkspacePolicy.target(status(inner), fold, 820))
    }

    @Test fun `panel shape and a convertible PC hinge cannot turn tablets into folding phones`() {
        for (fold in listOf(
            WorkspacePolicy.fold("Square tablet", hasHinge = false),
            WorkspacePolicy.fold("Convertible", hasHinge = true, pc = true),
        )) {
            assertFalse(fold)
            assertFalse(WorkspacePolicy.phoneLayout(fold, 820))
            assertNull(WorkspacePolicy.target(status(inner), fold, 820))
        }
    }

    @Test fun `foldables ignore internal pointers while tablets accept physical keyboard cases`() {
        for (fold in listOf(WorkspacePolicy.fold("Other", hasHinge = true), WorkspacePolicy.fold("SM-F976B"))) {
            assertFalse(WorkspacePolicy.dockInput(fold, virtual = false, external = false))
            assertTrue(WorkspacePolicy.dockInput(fold, virtual = false, external = true))
            assertFalse(WorkspacePolicy.dockInput(fold, virtual = true, external = true))
        }
        assertTrue(WorkspacePolicy.dockInput(fold = false, virtual = false, external = false))
        assertFalse(WorkspacePolicy.dockInput(fold = false, virtual = true, external = false))
    }

    @Test fun `Mi Pad stays desktop first and keeps touch and keyboard rules`() {
        val tablet = cover.copy(width = 3200, height = 1971, densityDpi = 320)
        assertFalse(WorkspacePolicy.phoneLayout(false, 880))
        assertFalse(WorkspacePolicy.fold("Xiaomi Pad 8 Pro"))
        assertNull(WorkspacePolicy.target(status(tablet), false, 880))
        assertEquals("mobile", UiModePolicy.mode(false, 11.2, 6.5))
        assertEquals("desktop", UiModePolicy.mode(true, 11.2, 6.5))
    }

    @Test fun `inner panel requires both peripherals and enough window width`() {
        assertNull(WorkspacePolicy.target(status(inner, false), true, 700))
        assertNull(WorkspacePolicy.target(status(inner, keyboard = false), true, 700))
        assertNull(WorkspacePolicy.target(status(inner), true, 420))
        assertEquals(0, WorkspacePolicy.target(status(inner), true, 700))
        assertNull(WorkspacePolicy.target(status(inner.copy(densityDpi = 0)), true, 700))
    }

    @Test fun `only one eligible presentation display wins over a closed phone`() {
        val screens = listOf(cover, monitor.copy(id = 1, isPrivate = true), monitor,
            monitor.copy(id = 3, isPresentation = false), monitor.copy(id = 4))
        val eligible = WorkspacePolicy.screens(screens) { it != 4 }
        assertEquals(2, WorkspacePolicy.target(DockState.decide(eligible), true, 380))
        assertEquals(listOf(cover), WorkspacePolicy.screens(screens) { true })
        assertEquals(listOf(cover), WorkspacePolicy.screens(screens) { false })
    }

    @Test fun `desktop attachment clears stale graphics without touching phone jobs or broker`(@TempDir tmp: File) {
        val keep = listOf("omdroid-agent/omdroid-proxy.sock", "omdroid-work/omdroid-root.token",
            "omdroid-terminal/shell.sock", "omdroid-root/sock", "omdroid-root/watcher", "proot-314", ".X11-unix/X0")
        for (name in keep + "omarchy-runtime/omarchy-ready") File(tmp, name).apply {
            checkNotNull(parentFile).mkdirs()
            writeText(name)
        }
        SessionPrep(tmp).prepare(keepXServer = true, sharedLive = true)
        assertFalse(File(tmp, "omarchy-runtime/omarchy-ready").exists())
        keep.forEach { assertEquals(it, File(tmp, it).readText()) }
    }

    @Test fun `agent attachment leaves desktop and broker credentials unchanged`(@TempDir tmp: File) {
        val token = RootBrokerAuth.writeFreshToken(File(tmp, "omdroid-work"))
        val desktop = File(tmp, "omarchy-runtime")
        RootBrokerAuth.installToken(desktop, token)
        val marker = File(desktop, "omarchy-ready").apply { createNewFile() }
        SessionPrep(tmp, "omdroid-agent").prepare(true, true)
        RootBrokerAuth.installToken(File(tmp, "omdroid-agent"), token)
        assertEquals(token, RootBrokerAuth.tokenFile(desktop).readText().trim())
        assertTrue(marker.isFile)
    }

    @Test fun `separate runtime binds share one durable hard link directory`() {
        val agent = ProotCommandBuilder("/native", "/prefix", "omarchy", runtimeName = "omdroid-agent")
        val desktop = ProotCommandBuilder("/native", "/prefix", "omarchy")
        assertTrue(agent.buildHeadlessCommand(prepareStorage = false).contains("/prefix/tmp/omdroid-agent:/run/user/1000"))
        assertEquals(desktop.buildEnvironment(1, 2, 1, 60000)["PROOT_L2S_DIR"],
            agent.buildHeadlessEnvironment()["PROOT_L2S_DIR"])
    }

    @Test fun `explicit UI pin survives monitor and touch requests`(@TempDir tmp: File) {
        val mode = UiModeFile(tmp)
        mode.writePin("mobile")
        assertEquals("mobile", mode.apply(true, 8.0, 6.5, "desktop").effective)
        mode.writePin("auto")
        assertEquals("desktop", mode.apply(false, 6.5, 6.5, "desktop").effective)
        assertEquals("mobile", mode.apply(true, 8.0, 6.5, "mobile").effective)
    }

    @Test fun `auto launch is once per attach and a late boot cannot steal the phone`() {
        val trigger = DockActivation()
        assertEquals(DockActivation.Action.OPEN, trigger.decide(2, true, true, true))
        assertEquals(DockActivation.Action.KEEP, trigger.decide(2, true, true, true))
        assertEquals(DockActivation.Action.HIDE, trigger.decide(null, true, false, false))
        assertTrue(trigger.cancelled)
        assertEquals(DockActivation.Action.OPEN, trigger.decide(0, true, true, true))
        assertFalse(trigger.cancelled)
        assertEquals(DockActivation.Action.OPEN, trigger.decide(2, true, true, true))
        assertEquals(DockActivation.Action.KEEP, trigger.decide(2, true, true, true))
    }

    @Test fun `lock prevents activation and a background event only offers an action`() {
        val trigger = DockActivation()
        assertEquals(DockActivation.Action.KEEP, trigger.decide(2, true, true, false))
        assertEquals(DockActivation.Action.OFFER, trigger.decide(2, true, false, true))
        assertEquals(DockActivation.Action.KEEP, trigger.decide(2, true, false, true))
        assertEquals(DockActivation.Action.OPEN, trigger.decide(2, true, true, true))
        trigger.manual(2)
        assertEquals(DockActivation.Action.KEEP, trigger.decide(null, true, true, true))
        assertEquals(DockActivation.Action.KEEP, trigger.decide(0, false, true, true))
    }

    @Test fun `stale desktop symlinks cannot remove a live terminal directory`(@TempDir tmp: File) {
        val runtime = File(tmp, "omarchy-runtime").apply { mkdir() }
        val peer = File(tmp, "omdroid-terminal").apply { mkdir() }
        val marker = File(peer, "work").apply { createNewFile() }
        java.nio.file.Files.createSymbolicLink(File(runtime, "alias").toPath(), peer.toPath())
        SessionPrep(tmp).prepare(sharedLive = true)
        assertTrue(marker.isFile)
    }

    @Test fun `cleanup refuses redirected parent directories before touching a live token`(@TempDir tmp: File) {
        val terminal = File(tmp, "omdroid-terminal").apply { mkdir() }
        val socket = File(terminal, "sock").apply { createNewFile() }
        val token = RootBrokerAuth.writeFreshToken(terminal)
        val link = File(tmp, "omdroid-root")
        java.nio.file.Files.createSymbolicLink(link.toPath(), terminal.toPath())
        assertThrows(IllegalStateException::class.java) { SessionPrep(tmp).prepare() }
        RootBrokerAuth.clearToken(link)
        assertTrue(socket.exists())
        assertEquals(token, RootBrokerAuth.tokenFile(terminal).readText().trim())
    }

    @Test fun `an automatic desktop cannot migrate to the phone in the background when a monitor is replaced`() {
        val trigger = DockActivation()
        assertEquals(DockActivation.Action.OPEN, trigger.decide(2, true, true, true))
        assertEquals(DockActivation.Action.HIDE, trigger.decide(3, true, false, true))
        assertTrue(trigger.cancelled)
        assertEquals(DockActivation.Action.OPEN, trigger.decide(3, true, true, true))
    }

    @Test fun `turning automation off does not uncancel an unplugged boot`() {
        val trigger = DockActivation()
        trigger.decide(2, true, true, true)
        trigger.decide(null, true, false, true)
        trigger.decide(null, false, true, true)
        assertTrue(trigger.cancelled)
        trigger.manual(null)
        assertFalse(trigger.cancelled)
    }

    @Test fun `Samsung secondary internal panel is never a monitor even with the presentation flag`() {
        for ((active, inactive) in listOf(cover to inner, inner to cover)) {
            val second = inactive.copy(id = 1, isDefault = false, isPresentation = true, isInternal = true)
            assertEquals(listOf(active), WorkspacePolicy.screens(listOf(active, second)) { true })
            assertEquals(listOf(active, monitor), WorkspacePolicy.screens(listOf(active, second, monitor)) { true })
        }
    }

    @Test fun `unplug lock and opt out before the listener fires suppress automatic handover`() {
        for ((target, enabled, unlocked) in listOf(Triple(null, true, true), Triple(3, true, true),
            Triple(2, false, true), Triple(2, true, false))) {
            val trigger = DockActivation()
            assertEquals(DockActivation.Action.OPEN, trigger.decide(2, true, true, true))
            assertFalse(trigger.allowHandover(target, enabled, unlocked))
            assertFalse(trigger.allowHandover(2, true, true))
            trigger.manual(null)
            assertTrue(trigger.allowHandover(null, false, true))
        }
    }

    @Test fun `manual desktop on inner screen stays open after keyboard and pointer disconnect`() {
        val trigger = DockActivation()
        trigger.manual(null)
        assertEquals(DockActivation.Action.KEEP, trigger.decide(0, true, true, true, visibleDesktop = 0))
        assertFalse(trigger.isAutomatic)
        assertEquals(DockActivation.Action.KEEP, trigger.decide(null, true, true, true, visibleDesktop = 0))
    }

    @Test fun `ten dock cycles suppress duplicates and keep the monitor when closing the Fold`() {
        val trigger = DockActivation()
        repeat(10) {
            fun transition(panel: DisplayInfo, pointer: Boolean, external: Boolean): DockActivation.Action {
                val displays = if (external) listOf(panel, monitor) else listOf(panel)
                val status = DockState.decide(displays, InputPresence(true, pointer))
                val target = WorkspacePolicy.target(status, true, if (panel == cover) 384 else 802)
                return trigger.decide(target, true, true, true)
            }
            assertEquals(DockActivation.Action.KEEP, transition(cover, true, false))
            assertEquals(DockActivation.Action.KEEP, transition(inner, false, false))
            assertEquals(DockActivation.Action.OPEN, transition(inner, true, false))
            assertTrue(trigger.allowHandover(0, true, true))
            assertEquals(DockActivation.Action.KEEP, transition(inner, true, false))
            assertEquals(DockActivation.Action.OPEN, transition(inner, true, true))
            assertEquals(DockActivation.Action.KEEP, transition(cover, true, true))
            assertTrue(trigger.allowHandover(2, true, true))
            assertEquals(DockActivation.Action.HIDE, transition(cover, true, false))
            assertFalse(trigger.allowHandover(null, true, true))
        }
    }

    @Test fun `live scale follows the screen hosting X even when a monitor is attached`() {
        val dock = DockState.decide(listOf(inner, monitor))
        val here = WorkspacePolicy.onDisplay(dock, 0)
        assertFalse(here.docked)
        assertNull(here.launchDisplayId)
        assertEquals(2, UiScale.forDisplay(null, here.builtin))
        assertEquals(1, UiScale.forDisplay(null, WorkspacePolicy.onDisplay(dock, 2).display))
        assertEquals(here, WorkspacePolicy.onDisplay(dock, 3))
        assertEquals(dock, WorkspacePolicy.onDisplay(dock, 2))
    }

    @Test fun `memory pressure defers cold desktop and preserves access to a live one`() {
        val threshold = 250_000_000L
        val edge = threshold + 400_000_000L
        assertTrue(WorkspacePolicy.deferDesktop(false, true, false, edge, threshold))
        assertFalse(WorkspacePolicy.deferDesktop(false, true, false, edge + 1, threshold))
        assertFalse(WorkspacePolicy.deferDesktop(false, false, false, edge, threshold))
        assertTrue(WorkspacePolicy.deferDesktop(false, false, true, edge + 1, threshold))
        assertFalse(WorkspacePolicy.deferDesktop(true, true, true, 1, threshold))
    }
}
