package com.phoshdroid.app

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HomeLibraryTest {
    private val phone = HomeItem("android/0/phone", "Phone", "Android")
    private val camera = HomeItem("android/0/camera", "Camera", "Android")
    private val game = HomeItem("android/0/fun", "Chess", "Android", game = true)
    private val files = HomeItem("app/folio.desktop", "Files", "Linux", window = true)
    private val web = HomeItem("app/chromium.desktop", "Android browser", "Browser")
    private val write = HomeItem("app/omawrite.desktop", "Write", "Linux", window = true)
    private val items = HomeLibrary.dock + listOf(phone, files, camera, game, write, web, HomeLibrary.vectorRun)

    @Test fun `mixed pins resolve against installed components in saved order`() {
        assertEquals(listOf(phone, files, camera, write), HomeLibrary.pinned(items, null))
        assertEquals(listOf(web, phone), HomeLibrary.pinned(items, listOf(web.key, "old", phone.key, web.key)))
        assertTrue(HomeLibrary.pinned(items, emptyList()).isEmpty())
        assertEquals(4, HomeLibrary.pinned(items, items.map { it.key }).size)
    }

    @Test fun `only Desktop itself opens X11 on the first tap`() {
        val shortcut = web.copy(key = "app/game.desktop", game = true, window = true)
        assertEquals(listOf("desktop"), items.filter { it.route == HomeRoute.DESKTOP }.map { it.key })
        assertEquals(HomeRoute.GAMES, HomeLibrary.dock.last().route)
        for ((item, expected) in listOf(web to HomeRoute.WEB, shortcut to HomeRoute.WINDOW,
            HomeLibrary.vectorRun to HomeRoute.WINDOW, shortcut.copy(steam = true) to HomeRoute.CONFIRM_DESKTOP)) {
            val pin = HomeLibrary.pinned(listOf(item), listOf(item.key)).single()
            assertEquals(expected, pin.route)
            assertEquals(expected, HomeLibrary.filter(listOf(item), Shelf.ALL, item.name).single().route)
        }
        assertEquals("vector-run.desktop", HomeLibrary.vectorRun.desktopId)
        assertEquals("vector-run", HomeLibrary.vectorRun.desktopFallbackId)
        assertEquals(HomeRoute.WINDOW, files.route)
        assertEquals(HomeRoute.ANDROID, game.route)
    }

    @Test fun `Linux starts with standalone apps while explicit searches still rank by name`() {
        assertEquals(listOf(files, write), HomeLibrary.filter(items, Shelf.LINUX, "").take(2))
        assertEquals(listOf(web, files, HomeLibrary.vectorRun, write), HomeLibrary.filter(items, Shelf.ALL, "standalone"))
        assertEquals(web, HomeLibrary.filter(items, Shelf.LINUX, "chromium").first())
    }

    @Test fun `all bundled and newly discovered applications open independently of the fast path hint`() {
        val asset = Path.of("src/homePreview/assets/home-apps.json")
        val raw = Files.readString(if (Files.exists(asset)) asset else Path.of("app").resolve(asset))
        val entries = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"").findAll(raw)
            .map { HomeItem("app/" + it.groupValues[1], "Entry", "Linux") }.toList()
        assertEquals(33, entries.map { it.key }.distinct().size)
        assertEquals(mapOf(HomeRoute.WEB to 12, HomeRoute.WINDOW to 21), entries.groupingBy { it.route }.eachCount())
        entries.forEach {
            assertEquals(it.route, it.copy(window = true).route)
            assertTrue(HomeLibrary.validId(it.desktopId))
        }
        assertEquals(HomeRoute.WINDOW, HomeItem("app/new-app.desktop", "New app", "Linux").route)
    }

    @Test fun `search combines sources and respects game classification`() {
        assertEquals(listOf(web), HomeLibrary.filter(items, Shelf.LINUX, "linux CHROM"))
        assertEquals(listOf(game), HomeLibrary.filter(items, Shelf.PHONE, "chess"))
        assertEquals(listOf(game, HomeLibrary.dock.last(), HomeLibrary.vectorRun),
            HomeLibrary.filter(items, Shelf.GAMES, ""))
        assertEquals(listOf(HomeLibrary.dock[2]), HomeLibrary.filter(items, Shelf.ALL, "omarchy  agent"))
        assertTrue(HomeLibrary.filter(items, Shelf.LINUX, "phone").isEmpty())
    }

    @Test fun `the desktop appears once and wins over apps labelled Desktop in drawer searches`() {
        val desktop = items.single { it.key == "desktop" }
        assertEquals("Omarchy Desktop", desktop.launcherName)
        for (shelf in listOf(Shelf.ALL, Shelf.LINUX, Shelf.PHONE)) {
            assertEquals(1, HomeLibrary.filter(items, shelf, "").count { it == desktop })
            for (query in listOf("desktop", "omarchy   DESKTOP", "X11")) {
                assertEquals(desktop, HomeLibrary.filter(items, shelf, query).first())
            }
        }
        assertFalse(desktop.android) // Keep the direct session route, not a LauncherApps lookup.
        assertFalse(desktop in HomeLibrary.filter(items, Shelf.GAMES, ""))
    }

    @Test fun `only a matching in-process ticket can dispatch a guest selection once`() {
        val superseded = HomeLibrary.request(files.desktopId)
        val current = HomeLibrary.request(web.desktopId)
        assertNull(HomeLibrary.consume(superseded))
        assertNull(HomeLibrary.consume(web.desktopId))
        assertNull(HomeLibrary.consume(null))
        assertEquals(web.desktopId, HomeLibrary.consume(current)?.id)
        assertNull(HomeLibrary.consume(current))
    }

    @Test fun `no guest request accepts shell text or file paths`() {
        for (id in listOf("/tmp/a.desktop", "../bad.desktop", "x.desktop\n", "a;b.desktop", "x", "a".repeat(181)+".desktop")) {
            assertThrows(IllegalArgumentException::class.java) { HomeLibrary.request(id) }
        }
        assertTrue(HomeLibrary.validId("vector-run"))
        assertTrue(HomeLibrary.validId("org.gnome.Papers.desktop"))
    }

    @Test fun `request publication never clobbers an unread tap or follows a link`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val file = runtime.resolve("open-home-app")
        assertTrue(HomeLibrary.enqueue(dir.toFile(), files.desktopId))
        assertFalse(HomeLibrary.enqueue(dir.toFile(), web.desktopId))
        assertEquals(files.desktopId, Files.readString(file))
        Files.delete(file)
        val victim = Files.writeString(dir.resolve("victim"), "safe")
        Files.createSymbolicLink(file, victim)
        assertFalse(HomeLibrary.enqueue(dir.toFile(), web.desktopId))
        assertEquals("safe", Files.readString(victim))
    }

    @Test fun `no catalog follows guest links or reads unbounded input`(@TempDir dir: Path) {
        val runtime = Files.createDirectories(dir.resolve("usr/tmp/omarchy-runtime"))
        val path = runtime.resolve("home-apps.json")
        Files.writeString(path, "[]")
        assertEquals("[]", HomeLibrary.catalog(dir.toFile()))
        Files.write(path, ByteArray(HomeLibrary.LIMIT + 1))
        assertNull(HomeLibrary.catalog(dir.toFile()))
        Files.delete(path)
        Files.createSymbolicLink(path, Files.writeString(dir.resolve("other"), "[]"))
        assertNull(HomeLibrary.catalog(dir.toFile()))
        val link = Files.createDirectory(dir.resolve("linked"))
        Files.createSymbolicLink(link.resolve("usr"), dir.resolve("usr"))
        assertFalse(HomeLibrary.enqueue(link.toFile(), "vector-run"))
    }
}
