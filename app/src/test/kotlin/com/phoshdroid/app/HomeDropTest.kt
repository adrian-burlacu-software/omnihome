package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HomeDropTest {
    private val phone = "android/0/org.example/org.example.Main"
    private val linux = "app/folio.desktop"
    private val initial = HomeLayout.initial(listOf(phone, linux), true).promoteDock()
    private val store = HomeGames.store.key
    private val spot = HomeCell(store, 0, 3, 2)

    @Test fun `removed icons can be dropped back into their slot including the last icon`() {
        val missing = initial.remove("agent")
        val slot = missing.dockSlot("agent", .625f)!!
        assertEquals(2, slot)
        assertEquals(initial, missing.dropDock("agent", slot))
        val empty = initial.dock.fold(initial) { state, key -> state.remove(key) }
        val restored = empty.dropDock("terminal", empty.dockSlot("terminal", .7f)!!)!!
        assertEquals(listOf("terminal"), restored.dock)
        assertEquals(initial.cells, restored.cells)
        assertEquals(restored, HomeLayout.decode(restored.encode()))
    }

    @Test fun `dock drops use the final slot count and keep one pin across surfaces`() {
        assertEquals(0, initial.dockSlot(phone, 0f))
        assertEquals(4, initial.dockSlot(phone, 1f))
        assertEquals(3, initial.dockSlot("agent", 1f))
        val moved = initial.dropDock(phone, 1)!!
        assertNull(moved[phone])
        assertEquals(listOf("desktop", phone, "terminal", "agent", "games"), moved.dock)
        val fromFolder = initial.group(phone, linux)!!.dropDock(phone, 1)!!
        assertEquals(moved, fromFolder)
        val back = moved.dropApp(phone, initial[phone]!!, false)!!
        assertEquals(initial.dock, back.dock)
        assertEquals(initial[phone], back[phone])
    }

    @Test fun `full dock allows reordering but never displaces a pin or splits a folder`() {
        val full = initial.group(phone, linux)!!.pinDock(store)!!.pinDock("six")!!
        assertNull(full.dockSlot(phone, .5f))
        assertNull(full.dropDock(phone, 3))
        val moved = full.dropDock("six", 0)!!
        assertEquals(listOf("six") + full.dock.dropLast(1), moved.dock)
        assertEquals(full.cells, moved.cells)
        assertEquals(full, moved.dropDock("six", 5))
        assertEquals(full, full.dropDock("agent", 2))
    }

    @Test fun `hidden docks and invalid slots reject drops while the explicit menu can show a dock`() {
        val hidden = initial.copy(dockVisible = false)
        assertNull(hidden.dockSlot(linux, .5f))
        assertNull(hidden.dropDock(linux, 0))
        assertTrue(hidden.pinDock(linux)!!.dockVisible)
        assertNull(initial.dropDock(phone, -1))
        assertNull(initial.dropDock(phone, 5))
        assertNull(initial.dropDock("agent", 4))
        for (fraction in listOf(-.01f, 1.1f, Float.NaN)) assertNull(initial.dockSlot(phone, fraction))
    }

    @Test fun `drawer drops use the highlighted cell and survive a restart`() {
        val next = initial.dropApp(store, spot, false)!!
        assertEquals(spot, next[store])
        assertEquals(next, HomeLayout.decode(next.encode()))
        assertEquals(initial, next.remove(store))
    }

    @Test fun `dragging a pin from the list moves a single copy and retains its size`() {
        val large = initial.place(initial[phone]!!.copy(w = 2, page = 1))!!
        val moved = large[phone]!!.copy(page = 0, x = 2, y = 4)
        val next = large.dropApp(phone, moved, false)!!
        assertEquals(listOf(moved), next.cells.filter { it.key == phone })
        assertNull(large.dropApp(phone, moved.copy(w = 1), false))
    }

    @Test fun `dock and folder drags keep siblings and only detach on a valid drop`() {
        val grouped = initial.group(phone, linux)!!
        val fromDock = grouped.dropApp("games", spot.copy(key = "games"), false)!!
        assertEquals(initial.dock - "games", fromDock.dock)
        val moved = fromDock.dropApp(phone, HomeCell(phone, 1, 2, 4), false)!!
        assertNull(moved.parent(linux))
        assertEquals(initial[linux], moved[linux])
        assertNull(grouped.dropApp(phone, grouped.parent(phone)!!, true))
        assertNull(grouped.dropApp(phone, HomeCell(phone, 0, 1, 1), false))
        assertEquals(grouped, HomeLayout.decode(grouped.encode()))
    }

    @Test fun `dropping on the centre of an app creates a folder and respects its limit`() {
        var layout = initial.dropApp(store, initial[linux]!!, true)!!
        assertEquals(listOf(linux, store), layout.parent(linux)!!.folder!!.members)
        repeat(22) { layout = layout.dropApp("test$it", layout.parent(linux)!!, true)!! }
        assertNull(layout.dropApp("overflow", layout.parent(linux)!!, true))
        assertNull(initial.dropApp(phone, initial[phone]!!, true))
    }

    @Test fun `a drawer drop never displaces a widget or silently chooses a different cell`() {
        val busy = initial.add("@widget/7", 1, 4, 5)!!
        assertNull(busy.dropApp(store, spot.copy(page = 1), false))
        assertNull(busy.dropApp(store, busy["@widget/7"]!!, true))
        assertNull(busy.dropApp(store, spot.copy(x = 1, y = 3), false))
        assertNull(busy.dropApp(store, initial[HomeLayout.CLOCK]!!, true))
        assertNull(busy.dropApp(store, spot.copy(y = -1), false))
        assertNull(busy.dropApp(store, spot.copy(x = 4), false))
        assertNull(busy.dropApp(store, spot.copy(key = "other"), false))
    }

    @Test fun `edge hover can append exactly one page up to the limit`() {
        val last = spot.copy(page = initial.pages)
        assertEquals(last, initial.dropApp(store, last, false)!![store])
        assertNull(initial.dropApp(store, last.copy(page = initial.pages + 1), false))
        val max = initial.copy(pages = HomeLayout.MAX_PAGES)
        assertNull(max.dropApp(store, last.copy(page = HomeLayout.MAX_PAGES), false))
    }

    @Test fun `search commands files and synthetic entries cannot become app pins or folder members`() {
        for (bad in listOf("@command/options", "@file/1", "@steam/portal", "@widget/8",
            HomeLayout.CLOCK, "@folder/id", HomeGames.RETIRED_STREAM, "", "bad\nname")) {
            assertNull(initial.dropApp(bad, spot.copy(key = bad), false), bad)
            assertNull(initial.dropApp(bad, initial[linux]!!, true), bad)
            assertNull(initial.dropDock(bad, 0), bad)
        }
    }

    @Test fun `after uninstall only the exact package and Android user are unpinned across surfaces`() {
        val other = phone.replace("/0/", "/12/")
        val neighbor = phone.replace("example/", "example.more/")
        val extra = phone + "Secondary"
        val third = phone + "Third"
        val before = initial.group(phone, linux)!!.pinDock(extra)!!
            .add(third, 0)!!.add(other, 1)!!.add(neighbor, 1)!!.add("@widget/5", 1)!!
        val after = before.withoutPackage(0, "org.example")
        for (key in listOf(phone, extra, third)) assertFalse(after.pinned(key))
        for (key in listOf(other, neighbor, "@widget/5")) assertEquals(before[key], after[key])
        assertEquals(initial[linux], after[linux])
        assertEquals(initial.dock, after.dock)
        assertEquals(after, after.withoutPackage(0, "org.example"))
        assertEquals(before, before.withoutPackage(1, "org.example"))
    }
}
