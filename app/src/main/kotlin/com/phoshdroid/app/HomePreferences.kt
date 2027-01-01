package com.phoshdroid.app

import java.util.Base64

internal enum class HomeGesture(val label: String, val defaultAction: String) {
    UP("Swipe up", "drawer"), DOWN("Swipe down", "search"), DOUBLE("Double tap empty space", "none")
}

internal object HomeProfiles {
    const val BASE = "layout.v1"
    const val WIDE = "layout.wide"
    const val SPLIT = "layout.split"
    val keys = listOf(BASE, WIDE)
    fun active(isWide: Boolean, split: Boolean) = if (isWide && split) WIDE else BASE
    fun page(key: String) = if (key == WIDE) "widePage" else "currentPage"

    fun read(values: Map<String, *>) = keys.mapNotNull { key ->
        val raw = values[key] as? String ?: return@mapNotNull null
        val layout = HomeLayout.decode(raw) ?: return@mapNotNull null
        key to if (raw.startsWith("v1 ")) layout.promoteDock() else layout
    }.toMap()

    fun widgetIds(layouts: Collection<HomeLayout>) = layouts.flatMap { layout ->
        layout.cells.mapNotNull { it.widgetId }
    }.toSet()
}

/** A portable backup never acquires or releases a widget ID, a document grant or notification access. */
internal object HomeBackup {
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val HEADER = "Omdroid Home 1"
    private val prefixes = listOf("alias/", "hidden/", "icon/", "gesture/")
    fun managed(key: String) = key == "iconPack" || key == HomeProfiles.SPLIT ||
        key in HomeProfiles.keys || prefixes.any { key.startsWith(it) }

    private fun pack(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
    private fun unpack(value: String) = Base64.getDecoder().decode(value).decodeToString(throwOnInvalidSequence = true)

    fun encode(values: Map<String, *>): ByteArray {
        val layouts = HomeProfiles.read(values)
        require(HomeProfiles.BASE in layouts)
        val result = buildString {
            append(HEADER)
            for ((key, value) in values.toSortedMap()) {
                if (!managed(key)) continue
                val safe = if (key in HomeProfiles.keys) {
                    val layout = layouts.getValue(key)
                    layout.copy(cells = layout.cells.filter { it.widgetId == null }).encode()
                } else value.toString()
                append("\n${pack(key)}:${pack(safe)}")
            }
        }.toByteArray()
        require(result.size <= MAX_BYTES)
        return result
    }

    fun decode(data: ByteArray, existing: Map<String, HomeLayout>): Map<String, Any> {
        require(data.size in 1..MAX_BYTES)
        val lines = data.decodeToString(throwOnInvalidSequence = true).lineSequence().iterator()
        require(lines.next() == HEADER)
        val result = mutableMapOf<String, Any>()
        for (line in lines) {
            val key = unpack(line.substringBefore(':'))
            val value = unpack(line.substringAfter(':'))
            require(result.size < 8192 && managed(key) && key !in result)
            if (key.contains('/')) require(homeKey(key.substringAfter('/')))
            result[key] = when {
                key in HomeProfiles.keys -> {
                    val layout = requireNotNull(HomeLayout.decode(value))
                    require(layout.cells.none { it.widgetId != null })
                    val hosted = existing[key]?.cells.orEmpty().filter { it.widgetId != null }
                    requireNotNull(layout.fit(hosted)).encode()
                }
                key == HomeProfiles.SPLIT || key.startsWith("hidden/") -> value.toBooleanStrict()
                key.startsWith("alias/") -> value.also { require(homeLabel(it)) }
                key.startsWith("gesture/") -> value.also {
                    require(HomeGesture.entries.any { g -> g.name == key.substringAfter('/') } && homeKey(it))
                }
                else -> value.also { require(it.matches(Regex("[A-Za-z0-9_.-]{1,255}"))) }
            }
        }
        require(HomeProfiles.BASE in result)
        if (HomeProfiles.WIDE !in result) {
            require(result[HomeProfiles.SPLIT] != true)
            existing[HomeProfiles.WIDE]?.let { result[HomeProfiles.WIDE] = it.encode() }
        }
        return result
    }
}
