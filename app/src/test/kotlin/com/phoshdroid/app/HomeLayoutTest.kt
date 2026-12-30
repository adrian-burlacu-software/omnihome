package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.random.Random

class HomeLayoutTest {
    private val pins = listOf("android/0/com.example/Main", "app/write.desktop", "agent.example", "app/steam-1148350-auto")
    private val start = HomeLayout.initial(pins, true)

    @Test fun `migrates ordered pins and former dock exactly once`() {
        assertEquals(pins, start.cells.filter { it.y == 3 }.sortedBy { it.x }.map { it.key })
        assertEquals(HomeLibrary.dock.map { it.key }, start.cells.filter { it.y == 4 }.map { it.key })
        assertEquals(2, start.pages)
        assertEquals(HomeCell(HomeLayout.CLOCK, 0, 0, 0, 4, 2), start[HomeLayout.CLOCK])
        assertEquals(start, HomeLayout.decode(start.encode()))
    }

    @Test fun `empty legacy pins and hidden clock stay empty`() {
        assertEquals(HomeLibrary.dock.map { it.key }, HomeLayout.initial(listOf(""), false).cells.map { it.key })
        assertEquals(5, HomeLayout.initial(listOf("android/a", "android/a", "games", "@widget/200", "\r"), false).cells.size)
    }

    @Test fun `moves and swaps apps without changing identities`() {
        val games = start["games"]!!
        val phone = start[pins[0]]!!
        val swapped = start.place(phone.copy(x = games.x, y = games.y))!!
        assertEquals(games.copy(key = phone.key), swapped[phone.key])
        assertEquals(phone.copy(key = games.key), swapped[games.key])
        assertEquals(start, swapped.place(phone))
    }

    @Test fun `rejects collisions including partial overlaps and off grid drops`() {
        val clock = start[HomeLayout.CLOCK]!!
        assertNull(start.place(clock.copy(y = 2)))
        assertNull(start.place(clock.copy(x = -1)))
        assertNull(start.place(clock.copy(page = 3)))
        assertNull(start.place(clock.copy(w = Int.MAX_VALUE)))
        assertNull(start.place(clock.copy(h = 0)))
        assertNull(start.place(clock.copy(key = "unknown")))
        assertNull(start.place(start["terminal"]!!.copy(w = 2)))
    }

    @Test fun `full pages spill into free space then create a page`() {
        val busy = start.add("@widget/1", 1, 4, 5)!!
        val lastRow = busy.add("@widget/2", 1, 4, 1)!!
        assertEquals(0, lastRow["@widget/2"]!!.page)
        val new = lastRow.add("extra", 0)!!
        assertEquals(3, new.pages)
        assertEquals(2, new["extra"]!!.page)
        assertEquals(lastRow, new.remove("extra").removeEmptyPage(2))
        assertNull(new.removeEmptyPage(2))
    }

    @Test fun `widgets survive page edits and resetting app pins`() {
        val changed = start.place(start[HomeLayout.CLOCK]!!.copy(w = 2, h = 1, page = 1))!!
            .add("@widget/42", 0, 2, 3)!!.add("extra", 1)!!
        val reset = changed.resetApps(pins.reversed())!!
        assertEquals(setOf(42), reset.cells.mapNotNull { it.widgetId }.toSet())
        assertEquals(changed["@widget/42"], reset["@widget/42"])
        assertEquals(changed[HomeLayout.CLOCK], reset[HomeLayout.CLOCK])
        assertNull(reset["extra"])
        assertEquals(reset, HomeLayout.decode(reset.encode()))
    }

    @Test fun `empty page deletion shifts later pages and always keeps one`() {
        val only = HomeLayout(1, emptyList())
        assertNull(only.removeEmptyPage(0))
        val new = start.place(start["desktop"]!!.copy(page = 2))!!
        assertEquals(1, new.removeEmptyPage(1)!!["desktop"]!!.page)
        assertNull(new.removeEmptyPage(0))
        assertNull(new.removeEmptyPage(-1))
    }

    @Test fun `corrupt layouts never create duplicate hosts or overlapping cells`() {
        for (raw in listOf(null, "", "v1 0", "v1 10", "v3 2", "v1 1\n0 0 0 1", "v1 1\n0 4 0 1 1 app",
                "v1 1\n0 0 0 1 1 @widget/0", "v1 2\n0 0 0 1 1 @widget/5\n1 1 1 1 1 @widget/5",
                "v1 2\n0 0 0 1 1 @widget/05", "v1 2\n0 0 0 1 1 app\n0 0 0 2 2 other")) {
            assertNull(HomeLayout.decode(raw), raw)
        }
    }

    @Test fun `last page refuses overflow with all existing widgets preserved`() {
        var full = HomeLayout(1, emptyList())
        for (i in 1..HomeLayout.MAX_PAGES) full = full.add("@widget/$i", 0, 4, 5)!!
        assertNull(full.add("extra", 0))
        assertNull(full.add("@widget/1", 2))
        assertNull(full.resetApps(pins))
        assertEquals(full, HomeLayout.decode(full.encode()))
    }

    @Test fun `mixed drag and resize operations preserve all keys and round trip`() {
        val random = Random(17)
        var state = start
        repeat(700) {
            val picked = state.cells.random(random)
            state = state.place(picked.copy(
                page = random.nextInt(state.pages + 1), x = random.nextInt(4), y = random.nextInt(5),
                w = random.nextInt(1, 3), h = random.nextInt(1, 3),
            )) ?: state
            assertEquals(start.cells.map { it.key }, state.cells.map { it.key })
            assertEquals(state, HomeLayout.decode(state.encode()))
        }
    }
}
