package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.Base64

class HomeCustomizationTest {
    private val phone = "android/0/org.example/org.example.Camera"
    private val linux = "app/folio.desktop"
    private val original = HomeLayout.initial(listOf(phone, linux), true)
    private val layout = original.promoteDock()
    private val grouped = layout.group(phone, linux)!!

    @Test fun `upgrade promotes only untouched dock and preserves the old clock and user pins`() {
        val raw = "v1 2\n" + original.cells.joinToString("\n") { "${it.page} ${it.x} ${it.y} ${it.w} ${it.h} ${it.key}" }
        assertEquals(layout, HomeProfiles.read(mapOf(HomeProfiles.BASE to raw))[HomeProfiles.BASE])
        assertEquals(4, layout.dock.size)
        assertEquals(original[phone], layout[phone])
        assertEquals(original[HomeLayout.CLOCK], layout[HomeLayout.CLOCK])
        val custom = original.place(original["games"]!!.copy(page = 1))!!
        assertEquals(custom, custom.promoteDock())
        assertEquals(original, HomeProfiles.read(mapOf(HomeProfiles.BASE to original.encode()))[HomeProfiles.BASE])
    }

    @Test fun `mixed folders keep a stable identity while moving between pages and adding members`() {
        val cell = grouped.parent(phone)!!
        assertEquals(listOf(linux, phone), cell.folder!!.members)
        val moved = grouped.place(cell.copy(page = 1))!!
        val more = moved.add("app/write.desktop", 0)!!.group("app/write.desktop", cell.key)!!
        assertEquals(cell.key, more.parent(linux)!!.key)
        assertEquals(1, more.parent(linux)!!.page)
        assertEquals(more, HomeLayout.decode(more.encode()))
        assertNull(more.add(phone, 0))
        assertNull(more.group(HomeLayout.CLOCK, cell.key))
        assertNull(more.group(cell.key, HomeLayout.CLOCK))
    }

    @Test fun `moving a folder member to the dock unwraps the last member without duplicates`() {
        val next = grouped.pinDock(phone)!!
        assertEquals(linux, next[linux]!!.key)
        assertEquals(phone, next.dock.last())
        assertNull(next.parent(linux))
        assertNull(next.pinDock(phone))
        assertNull(next.pinDock(HomeLayout.CLOCK))
        assertNull(next.pinDock("six")!!.pinDock("seven"))
        assertEquals(next, HomeLayout.decode(next.encode()))
    }

    @Test fun `new grids keep the dock and widgets or reject the change atomically`() {
        val hosted = grouped.add("@widget/29", 1, 4, 4)!!
        assertNull(hosted.regrid(3, 4))
        assertNull(hosted.regrid(9, 8))
        val wide = hosted.regrid(8, 8)!!
        assertEquals(hosted.cells, wide.cells)
        assertEquals(hosted, wide.regrid(4, 5))
        val cover = original.regrid(3, 4)!!
        assertEquals(3, cover[HomeLayout.CLOCK]!!.w)
        assertEquals(original.cells.map { it.key }.toSet(), cover.cells.map { it.key }.toSet())
        assertEquals(cover, HomeLayout.decode(cover.encode()))
    }

    @Test fun `command prefix excludes even an exact matching app alias on the universal shelf`() {
        val apps = listOf(HomeItem(phone, ">Grid and dock", "Android"))
        assertTrue(HomeLibrary.filter(apps, Shelf.ALL, "  >grid").isEmpty())
        assertEquals(apps, HomeLibrary.filter(apps, Shelf.ALL, "grid"))
        assertEquals(apps, HomeLibrary.filter(apps, Shelf.PHONE, ">grid"))
    }

    @Test fun `clock visibility follows the active layout after a fold or restore`() {
        val shared = HomeAppearance(clock = HomeClock.H24)
        val cover = layout.remove(HomeLayout.CLOCK)
        assertEquals(HomeClock.HIDDEN, shared.forLayout(cover).clock)
        assertEquals(HomeClock.H24, shared.forLayout(layout).clock)
        assertEquals(HomeClock.SYSTEM, shared.copy(clock = HomeClock.HIDDEN).forLayout(layout).clock)
        assertEquals(shared, shared.forLayout(null))
    }

    @Test fun `wide widgets survive removing a shared binding from the cover`() {
        val withWidget = layout.add("@widget/7", 1)!!
        val profiles = mapOf(HomeProfiles.BASE to withWidget.remove("@widget/7").encode(),
            HomeProfiles.WIDE to withWidget.regrid(6, 5)!!.encode())
        val both = HomeProfiles.read(profiles)
        assertEquals(setOf(7), HomeProfiles.widgetIds(both.values))
        assertEquals(4, both.getValue(HomeProfiles.active(true, false)).columns)
        assertEquals(4, both.getValue(HomeProfiles.active(false, true)).columns)
        assertEquals(6, both.getValue(HomeProfiles.active(true, true)).columns)
        assertNotEquals(HomeProfiles.page(HomeProfiles.BASE), HomeProfiles.page(HomeProfiles.WIDE))
    }

    @Test fun `portable restore keeps local widgets and ignores all permission and runtime settings`() {
        val source = mapOf(HomeProfiles.BASE to grouped.add("@widget/77", 0)!!.encode(),
            HomeProfiles.WIDE to layout.regrid(7, 6)!!.encode(), HomeProfiles.SPLIT to true,
            "hidden/$phone" to true, "alias/$linux" to "My files", "gesture/DOWN" to linux,
            "icon/$linux" to "glyph.agent", "iconPack" to "org.example", "searchTree" to "content://private",
            "prewarm" to true, "currentPage" to 4)
        val local = layout.add("@widget/3", 1)!!
        val restored = HomeBackup.decode(HomeBackup.encode(source), mapOf(HomeProfiles.BASE to local))
        assertEquals(setOf(3), HomeProfiles.widgetIds(HomeProfiles.read(restored).values))
        assertEquals("My files", restored["alias/$linux"])
        assertEquals("glyph.agent", restored["icon/$linux"])
        assertEquals(true, restored["hidden/$phone"])
        assertEquals(linux, restored["gesture/DOWN"])
        assertFalse(restored.containsKey("searchTree"))
        assertFalse(restored.containsKey("prewarm"))
        assertFalse(restored.containsKey("currentPage"))
        assertEquals(grouped, HomeProfiles.read(restored).getValue(HomeProfiles.BASE).remove("@widget/3"))
    }

    @Test fun `a backup cannot smuggle widget IDs or unrelated preference keys`() {
        fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())
        val header = "Omdroid Home 1\n"
        val valid = b64(HomeProfiles.BASE) + ":" + b64(layout.encode())
        val widget = b64(HomeProfiles.BASE) + ":" + b64(layout.add("@widget/8", 1)!!.encode())
        val granted = b64("searchTree") + ":" + b64("content://private")
        for (data in listOf("garbage", header + widget, header + valid + "\n" + granted, header + valid + "\n" + valid)) {
            assertThrows(IllegalArgumentException::class.java) { HomeBackup.decode(data.toByteArray(), emptyMap()) }
        }
    }

    @Test fun `invalid folders grid overflow and hidden duplicate pins cannot load`() {
        for (raw in listOf("v2 2 4 5 true\tapp\n0 0 0 1 1 app",
                "v2 2 8 9 true", "v2 2 3 4 true\n0 3 0 1 1 app",
                "v2 1 4 5 true\n0 0 0 1 1 @folder/X\tFolder\tone\tone",
                "v2 1 4 5 true\n0 0 0 1 1 @folder/X\tFolder\tone\t@widget/3")) {
            assertNull(HomeLayout.decode(raw))
        }
    }
}
