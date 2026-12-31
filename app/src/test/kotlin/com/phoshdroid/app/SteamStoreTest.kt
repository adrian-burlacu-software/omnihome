package com.phoshdroid.app

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SteamStoreTest {
    private val art = "https://shared.akamai.steamstatic.com/store_item_assets/steam/apps/620/header.jpg?t=17"
    private val title = SteamTitle(620, "Portal 2", art)
    private val offer = """{"type":0,"name":"Portal 2","id":620,"final_price":163,"currency":"GBP",
        "discount_percent":80,"windows_available":true,"linux_available":true,"header_image":"$art"}"""
    private val detail = """{"620":{"success":true,"data":{"steam_appid":620,"name":"Portal 2","header_image":"$art",
        "price_overview":{"discount_percent":80,"final_formatted":"£1.63"},"platforms":{"linux":true},
        "release_date":{"date":"19 Apr, 2011"},"developers":["Valve"],"genres":[{"description":"Puzzle"}],
        "controller_support":"full","short_description":"A puzzle"}}}"""

    @Test fun `only an explicit steam command extracts text for the store`() {
        assertEquals("the powder toy", SteamStore.command("  >STEAM  the  powder toy "))
        assertEquals("猫 + / &", SteamStore.command("> steam 猫 + / &"))
        assertEquals("", SteamStore.command(">steam"))
        assertNull(SteamStore.suggestion(Shelf.ALL, "Document name"))
        assertNull(SteamStore.suggestion(Shelf.PHONE, ">steam abc"))
        assertEquals("@steam/abc", SteamStore.suggestion(Shelf.GAMES, "abc")?.key)
        assertEquals(HomeRoute.RESULT, SteamStore.suggestion(Shelf.ALL, ">steam abc")?.route)
        for (bad in listOf("steam", "portal", ">steaming", ">steam://run/1", ">team")) {
            assertNull(SteamStore.command(bad))
        }
    }

    @Test fun `store is a standalone Android item even after pinning and renaming`() {
        val store = HomeGames.store
        for (shelf in listOf(Shelf.ALL, Shelf.GAMES, Shelf.PHONE)) {
            assertEquals(store, HomeLibrary.filter(listOf(store), shelf, "steam store").single())
        }
        assertTrue(HomeLibrary.filter(listOf(store), Shelf.LINUX, "").isEmpty())
        assertEquals(HomeRoute.STORE, HomeLibrary.pinned(listOf(store.copy(name = "Shop")), listOf(store.key)).single().route)
        assertFalse(HomeLibrary.validId(store.key))
    }

    @Test fun `search terms and regions cannot add parameters or change destinations`() {
        val query = "A & B? cc=NZ# + / 模型"
        for (url in listOf(SteamStore.catalogUrl("GB#", query), SteamStore.searchPage(query))) {
            val uri = URI(url)
            assertEquals("store.steampowered.com", uri.host)
            assertNull(uri.rawFragment)
            assertEquals(query, URLDecoder.decode(uri.rawQuery.substringAfter("term=").substringBefore("&"), "UTF-8"))
        }
        assertEquals("GB", SteamStore.country("gb"))
        assertEquals("US", SteamStore.country("../"))
        assertTrue(SteamStore.catalogUrl("GB", " ").contains("featuredcategories/?cc=GB"))
        assertTrue(SteamStore.catalogUrl("GB", "test").endsWith("&cc=GB&l=english"))
        assertEquals(96, SteamStore.clean("a".repeat(500), 96).length)
        assertEquals("https://store.steampowered.com/app/620/", title.listing)
    }

    @Test fun `specials accept apps only and discard duplicate app IDs and package IDs`() {
        val raw = """{"specials":{"items":[$offer,$offer,{"type":1,"name":"Package","id":1},
            {"type":2,"name":"Bundle","id":2},null,{"type":0,"name":"Bad","id":0}]}}"""
        val first = SteamStore.listing(raw, SteamFeed.DEALS, false).single()
        assertEquals(title.id, first.id)
        assertEquals(listOf("Windows", "Linux"), first.platforms)
        assertEquals(80, first.discount)
        assertEquals(art, first.art)
        assertTrue(first.offer.contains("1.63") || first.offer.contains("1,63"))
    }

    @Test fun `search parses a different response shape and an unknown price stays unknown`() {
        val raw = """{"items":[{"id":620,"type":"app","name":"Portal 2","platforms":{"linux":true},
            "tiny_image":"$art","price":{"currency":"GBP","final":163}},{"id":1148350,"name":"The Powder Toy","type":"app"},
            {"id":9,"name":"Pack","type":"sub"}]}"""
        val items = SteamStore.listing(raw, SteamFeed.DEALS, true)
        assertEquals(2, items.size)
        assertNotNull(items.first().price)
        assertEquals(listOf("Linux"), items.first().platforms)
        assertEquals(art, items.first().art)
        assertNull(items.last().price)
        assertEquals(HomeGames.powder.key, items.last().localKey)
        val upcoming = """{"coming_soon":{"items":[{"type":0,"id":72,"name":"Soon","currency":"USD","final_price":0}]}}"""
        assertTrue(SteamStore.listing(upcoming, SteamFeed.UPCOMING, false).single().offer.isEmpty())
    }

    @Test fun `only a matching successful detail response supplies prices and controller support`() {
        val result = SteamStore.details(detail, 620)
        assertEquals("−80%  £1.63", result.offer)
        assertEquals("Valve", result.studio)
        assertEquals("Puzzle", result.genres)
        assertEquals("Full controller support", result.controller)
        assertEquals("Free", SteamStore.details(detail.replace("\"price_overview\"", "\"is_free\":true,\"price_overview\""), 620).price)
        for (bad in listOf(detail.replace("appid\":620", "appid\":42"), detail.replace("true", "false"))) {
            assertThrows(IllegalArgumentException::class.java) { SteamStore.details(bad, 620) }
        }
    }

    @Test fun `game descriptions decode entities once and remain plain text`() {
        val value = "The &quot;Test&quot; &#38; &#x26; &amp;quot; &#8238; &lt;tag&gt;"
        assertEquals("The \"Test\" & & &quot; <tag>", SteamStore.details(detail.replace("A puzzle", value), 620).blurb)
    }

    @Test fun `remote data cannot select a third party host or another game cover`() {
        assertEquals(art, SteamStore.image(art, 620))
        for (bad in listOf(art.replace("https", "http"), art.replace(".com", ".com.evil.invalid"),
            art.replace("shared.", "attacker@shared."), art.replace("620/", "620/../"), art + "&dest=1",
            art.replace("620/", "12/"), art + "#ignored", "file:///data/secrets", "about:blank")) {
            assertNull(SteamStore.image(bad, 620))
        }
    }

    @Test fun `bookmarks survive offline without stale prices and preserve saved order`() {
        val second = SteamTitle(1148350, "The Powder Toy")
        val raw = SteamStore.encode(listOf(title.copy(price = "£123"), second, title))
        assertFalse(raw.contains("£123"))
        assertEquals(listOf(title, second), SteamStore.restore(raw))
        assertTrue(SteamStore.restore("oops").isEmpty())
        assertTrue(SteamStore.restore(null).isEmpty())
        val bad = """[{"id":"12/3","name":"X"},{"id":4294967296,"name":"X"},{"id":2,"name":"A\u202eB","art":"file:///oops"}]"""
        assertEquals(listOf(SteamTitle(2, "A B")), SteamStore.restore(bad))
        assertEquals(100, SteamStore.restore(SteamStore.encode((1L..135L).map { SteamTitle(it, "A") })).size)
    }

    @Test fun `invalid app IDs and malformed titles cannot produce detail links`() {
        for (bad in listOf(0L, -4L, 4294967296L)) {
            assertThrows(IllegalArgumentException::class.java) { SteamStore.detailsUrl("GB", bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { SteamTitle(5, "\n") }
        assertThrows(IllegalArgumentException::class.java) { SteamTitle(5, "a\u2066b") }
    }

    @Test fun `catalogue controls desktop launches regardless of a matching store name`() {
        val game = HomeItem("app/omdroid-steam-620.desktop", "Alias", "Steam", game = true, steam = true)
        val android = game.copy(key = "android/0/620", name = title.name)
        val unknown = game.copy(key = "app/../foo.desktop")
        val items = listOf(unknown, android, HomeGames.store, HomeGames.library, HomeLibrary.vectorRun, HomeGames.powder, game)
        assertEquals(listOf(HomeGames.powder, game), SteamStore.local(items))
        assertEquals(game.key, title.localKey)
        assertEquals(HomeRoute.CONFIRM_DESKTOP, game.route)
        assertFalse(SteamStore.local(items - game).any { it.key == title.localKey })
    }

    private fun shortcut() = JSONObject("""{"id":"omdroid-index-abc.desktop","name":"Alias",
        "steam":true,"game":true,"steamId":"620"}""")

    @Test fun `direct play requires a canonical installed Steam ID attached to a Steam game`() {
        val entry = checkNotNull(homeCatalogItem(shortcut()))
        assertEquals("620", entry.steamId)
        assertEquals(HomeRoute.CONFIRM_DESKTOP, entry.route)
        for (value in listOf("0", "01", "620\n", "-1", "run/620", "4294967296", 620, true, JSONObject.NULL)) {
            val item = checkNotNull(homeCatalogItem(shortcut().put("steamId", value)))
            assertNull(item.steamId, value.toString())
        }
        for (json in listOf(shortcut().put("game", false), shortcut().put("steam", false),
            shortcut().put("steam", "true"), shortcut().put("id", "chromium.desktop"),
            shortcut().put("id", "omdroid-steam-621.desktop"))) {
            assertNull(checkNotNull(homeCatalogItem(json)).steamId)
        }
        assertNull(homeCatalogItem(shortcut().put("id", "../outside.desktop")))
    }

    @Test fun `store details match a managed shortcut by app ID and ignore names`() {
        val game = checkNotNull(homeCatalogItem(shortcut()))
        val wrong = game.copy(steamId = "621", name = title.name)
        assertNull(SteamStore.match(title, listOf(wrong)))
        assertEquals(game, SteamStore.match(title, listOf(game)))
        val legacy = checkNotNull(homeCatalogItem(shortcut().apply {
            remove("steamId")
            put("id", "omdroid-steam-620.desktop")
        }))
        assertNull(legacy.steamId)
        assertEquals(legacy, SteamStore.match(title, listOf(legacy)))
        assertEquals(game, SteamStore.match(title, listOf(legacy, game)))
        val powder = SteamTitle(SteamStore.POWDER, "The Powder Toy")
        assertEquals(HomeGames.powder, SteamStore.match(powder, listOf(HomeGames.powder)))
    }

    @Test fun `revalidating a tap rejects replaced targets and removed or downgraded shortcuts`() {
        val game = checkNotNull(homeCatalogItem(shortcut()))
        fun selection(vararg current: HomeItem) = SteamStore.selected(current.toList(), game.key, game.steamId)
        assertEquals(game, selection(game))
        assertNull(selection())
        assertNull(selection(game.copy(steamId = "621")))
        assertNull(selection(game.copy(steamId = null)))
        assertNull(selection(game.copy(key = "app/other.desktop")))
        assertNull(selection(game.copy(steam = false)))
        assertNull(selection(game.copy(game = false)))
        assertNull(SteamStore.selected(listOf(game), game.key, null))
        assertEquals(HomeGames.powder, SteamStore.selected(listOf(HomeGames.powder), HomeGames.powder.key, null))
    }

    @Test fun `streams are bounded even without a content length and cancellation stops reads`() {
        fun body(size: Int) = ByteArrayInputStream(ByteArray(size))
        assertEquals(8192, steamResponse(body(8192), 8192) {}.size)
        assertThrows(IOException::class.java) { steamResponse(body(8193), 8192) {} }
        val data = body(64000)
        assertThrows(IllegalStateException::class.java) { steamResponse(data, 100000) { error("cancel") } }
        assertEquals(64000, data.available())
    }
}
