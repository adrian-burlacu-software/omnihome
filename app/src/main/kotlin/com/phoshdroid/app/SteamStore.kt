package com.phoshdroid.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale

/** Store records are display data. Only a matching entry in Home's catalogue can be launched. */
internal data class SteamTitle(
    val id: Long,
    val name: String,
    val art: String? = null,
    val platforms: List<String> = emptyList(),
    val price: String? = null,
    val discount: Int = 0,
    val blurb: String = "",
    val release: String = "",
    val studio: String = "",
    val genres: String = "",
    val controller: String = "",
) {
    init {
        require(SteamStore.valid(id) && SteamStore.clean(name, 128) == name && name.isNotBlank())
    }

    val listing get() = "${SteamStore.BASE}app/$id/"
    val offer get() = listOfNotNull(if (discount in 1..100) "−$discount%" else null, price).joinToString("  ")
    val localKey get() = if (id == SteamStore.POWDER) HomeGames.powder.key else "app/omdroid-steam-$id.desktop"

    // No prices or ownership claims are persisted. Fetch fresh metadata on the next visit.
    fun bookmark() = JSONObject().put("id", id).put("name", name).put("art", art).toString()
}

internal enum class SteamFeed(val key: String, val label: String) {
    DEALS("specials", "Deals"), TOP("top_sellers", "Top sellers"),
    NEW("new_releases", "New"), UPCOMING("coming_soon", "Upcoming"),
}

internal object SteamStore {
    const val BASE = "https://store.steampowered.com/"
    const val POWDER = 1148350L
    const val SAVED = "steam.bookmarks"
    const val MAX_SAVED = 100
    const val MAX_QUERY = 96
    private val countryCodes = Locale.getISOCountries().toSet()
    private val imageHosts = setOf("shared.akamai.steamstatic.com", "shared.fastly.steamstatic.com",
        "cdn.akamai.steamstatic.com", "cdn.cloudflare.steamstatic.com", "cdn.fastly.steamstatic.com",
        "shared.cloudflare.steamstatic.com")
    private val badText = Regex("[\\p{Cc}\\p{Cf}]")
    private val spaces = Regex("\\s+")
    private val path = Regex("/(?:store_item_assets/)?steam/apps/([1-9][0-9]{0,9})/(?:[a-fA-F0-9]{32,64}/)?(?:capsule_[0-9]+x[0-9]+|header)\\.(?:jpg|png|webp)")

    // Resolving a command never contacts Steam. Only activating the row submits the term.
    fun command(query: String): String? {
        val text = query.trimStart()
        if (!text.startsWith('>')) return null
        val command = text.drop(1).trimStart()
        if (!command.startsWith("steam", true) || (command.length > 5 && !command[5].isWhitespace())) return null
        return clean(command.drop(5), MAX_QUERY)
    }

    fun suggestion(shelf: Shelf, query: String): HomeItem? {
        val term = when (shelf) {
            Shelf.ALL -> command(query) ?: return null
            Shelf.GAMES -> clean(query, MAX_QUERY).ifBlank { return null }
            else -> return null
        }
        return HomeItem("@steam/$term", if (term.isBlank()) "Browse Steam" else "Search Steam for $term", "Steam Store")
    }

    fun valid(id: Long) = id in 1..4294967295L
    fun country(code: String) = code.uppercase(Locale.ROOT).takeIf { it in countryCodes } ?: "US"
    fun clean(value: String, limit: Int) =
        value.replace(badText, " ").replace(spaces, " ").trim().take(limit).trimEnd()
    private fun encoded(query: String) = URLEncoder.encode(clean(query, MAX_QUERY), "UTF-8")
    fun searchPage(query: String) = "${BASE}search/?term=${encoded(query)}"
    fun catalogUrl(code: String, query: String): String {
        val api = if (query.isBlank()) "featuredcategories/?" else "storesearch/?term=${encoded(query)}&"
        return "${BASE}api/${api}cc=${country(code)}&l=english"
    }
    fun detailsUrl(code: String, id: Long): String {
        require(valid(id))
        return "${BASE}api/appdetails?appids=$id&cc=${country(code)}&l=english"
    }

    fun image(url: String?, id: Long): String? {
        if (url == null || url.length > 400 || !valid(id)) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.rawAuthority !in imageHosts || uri.fragment != null ||
            (uri.rawQuery != null && !uri.rawQuery.matches(Regex("t=[0-9]{1,15}")))) return null
        return url.takeIf { path.matchEntire(uri.rawPath)?.groupValues?.get(1) == id.toString() }
    }

    // Decode character references once. Do not render HTML, images or links from descriptions.
    private val entity = Regex("&(quot|amp|apos|gt|lt|nbsp|#x[0-9a-fA-F]{1,6}|#[0-9]{1,7});")
    private fun description(raw: String): String {
        val plain = entity.replace(raw) { match ->
            when (val value = match.groupValues[1]) {
                "quot" -> "\""
                "amp" -> "&"
                "apos" -> "'"
                "gt" -> ">"
                "lt" -> "<"
                "nbsp" -> " "
                else -> {
                    val n = if (value.startsWith("#x")) value.drop(2).toInt(16) else value.drop(1).toInt()
                    if (Character.isValidCodePoint(n) && n !in 0xd800..0xdfff) String(Character.toChars(n))
                    else match.value
                }
            }
        }
        return clean(plain, 720)
    }

    private fun JSONObject.string(key: String, max: Int = 128) = clean(opt(key) as? String ?: "", max)
    private fun JSONObject.id(key: String) = opt(key)?.toString()?.toLongOrNull()?.takeIf {
        valid(it) && it.toString() == opt(key)?.toString()
    }

    private fun money(raw: Any?, code: String): String? {
        val amount = raw?.toString()?.toLongOrNull()?.takeIf { it in 1..99999999999L } ?: return null
        val unit = runCatching { Currency.getInstance(code) }.getOrNull() ?: return null
        return NumberFormat.getCurrencyInstance(Locale.getDefault()).apply {
            currency = unit
            maximumFractionDigits = unit.defaultFractionDigits.coerceIn(0, 3)
            minimumFractionDigits = maximumFractionDigits
        }.format(amount / 100.0)
    }

    private fun platforms(obj: JSONObject?, suffix: String = "") = buildList {
        if (obj?.opt("windows$suffix") == true) add("Windows")
        if (obj?.opt("mac$suffix") == true) add("Mac")
        if (obj?.opt("linux$suffix") == true) add("Linux")
    }

    private fun parseRow(item: JSONObject, search: Boolean): SteamTitle? {
        if (if (search) item.opt("type") != "app" else item.opt("type") != 0) return null
        val id = item.id("id") ?: return null
        val name = item.string("name").ifBlank { return null }
        val billing = if (search) item.optJSONObject("price") else item
        val price = billing?.let { money(it.opt(if (search) "final" else "final_price"), it.string("currency")) }
        val art = image(item.string(if (search) "tiny_image" else "header_image", 400), id)
        val os = if (search) platforms(item.optJSONObject("platforms")) else platforms(item, "_available")
        val discount = if (price != null) item.optInt("discount_percent", 0) else 0
        return SteamTitle(id, name, art, os, price, discount)
    }

    fun listing(raw: String, feed: SteamFeed, search: Boolean): List<SteamTitle> {
        val root = JSONObject(raw)
        val items = (if (search) root else root.getJSONObject(feed.key)).getJSONArray("items")
        return (0 until minOf(items.length(), 100)).mapNotNull { i ->
            items.optJSONObject(i)?.let { parseRow(it, search) }
        }.distinctBy { it.id }
    }

    fun details(raw: String, id: Long): SteamTitle {
        val record = JSONObject(raw).getJSONObject(id.toString())
        require(record.opt("success") == true)
        val data = record.getJSONObject("data")
        require(data.id("steam_appid") == id)
        val price = data.optJSONObject("price_overview")
        val value = if (data.opt("is_free") == true) "Free" else price?.let {
            it.string("final_formatted", 40).ifBlank { money(it.opt("final"), it.string("currency")) }
        }
        val genres = data.optJSONArray("genres")
        val tags = (0 until minOf(genres?.length() ?: 0, 4)).mapNotNull {
            genres?.optJSONObject(it)?.string("description", 48)?.takeIf(String::isNotEmpty)
        }
        return SteamTitle(id, data.string("name"), image(data.string("header_image", 400), id),
            platforms(data.optJSONObject("platforms")), value, price?.optInt("discount_percent", 0) ?: 0,
            description(data.string("short_description", 2048)), data.optJSONObject("release_date")?.string("date").orEmpty(),
            clean(data.optJSONArray("developers")?.opt(0) as? String ?: "", 90), tags.joinToString("  ·  "),
            when (data.string("controller_support")) {
                "full" -> "Full controller support"
                "partial" -> "Partial controller support"
                else -> ""
            })
    }

    fun restore(raw: String?) = runCatching {
        if (raw == null || raw.length > 128 * 1024) return@runCatching emptyList()
        val data = JSONArray(raw)
        (0 until minOf(data.length(), MAX_SAVED)).mapNotNull { i ->
            val item = data.optJSONObject(i) ?: return@mapNotNull null
            val id = item.id("id") ?: return@mapNotNull null
            val name = item.string("name").ifEmpty { return@mapNotNull null }
            SteamTitle(id, name, image(item.string("art", 400), id))
        }.distinctBy { it.id }
    }.getOrDefault(emptyList())

    fun encode(titles: List<SteamTitle>) = titles.distinctBy { it.id }.take(MAX_SAVED)
        .joinToString(",", "[", "]") { it.bookmark() }

    fun local(items: List<HomeItem>) = items.filter {
        it.route == HomeRoute.POWDER || (it.game && it.steam && it.route == HomeRoute.CONFIRM_DESKTOP &&
            it.key.startsWith("app/") && HomeLibrary.validId(it.desktopId))
    }.distinctBy { it.key }

    // A Steam-created shortcut can replace the generated manifest entry.
    // Preserve the standalone Powder Toy option even if Steam also owns a copy.
    fun match(title: SteamTitle, local: List<HomeItem>): HomeItem? =
        local.firstOrNull { it.steamId == title.id.toString() }
            ?: local.firstOrNull { it.steamId == null && it.key == title.localKey }

    // A shortcut can change targets while the user is looking at the Store.
    // Match both fields against a fresh catalogue, including legacy null IDs.
    fun selected(items: List<HomeItem>, key: String, steamId: String?): HomeItem? =
        local(items).firstOrNull { it.key == key && it.steamId == steamId }
}
