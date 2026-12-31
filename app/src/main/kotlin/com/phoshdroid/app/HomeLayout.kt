package com.phoshdroid.app

import java.util.UUID

internal fun homeKey(key: String) = key.length in 1..512 && key.isNotBlank() && !key.startsWith('@') &&
    key.none(Char::isISOControl)

internal fun homeLabel(value: String) = value.length in 1..48 && value.isNotBlank() &&
    value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

internal data class HomeFolder(val title: String, val members: List<String>) {
    init {
        require(homeLabel(title) && members.size in 2..24 && members.all(::homeKey))
        require(members.distinct() == members)
    }
}

/** Cell coordinates and the order of folder members survive display and density changes. */
internal data class HomeCell(
    val key: String, val page: Int, val x: Int, val y: Int, val w: Int = 1, val h: Int = 1,
    val folder: HomeFolder? = null,
) {
    val widgetId get() = if (key.startsWith("@widget/")) key.substringAfter('/').toIntOrNull() else null
    val builtIn get() = key == HomeLayout.CLOCK || key == HomeLayout.BATTERY
    val app get() = !builtIn && widgetId == null
    fun valid(columns: Int, rows: Int) = when {
        folder != null -> key.startsWith("@folder/") && homeKey(key.removePrefix("@folder/"))
        builtIn -> true
        widgetId != null -> (widgetId ?: 0) > 0 && key == "@widget/$widgetId"
        else -> homeKey(key)
    } && w in 1..columns && h in 1..rows && x in 0..columns - w && y in 0..rows - h &&
        page in 0 until HomeLayout.MAX_PAGES

    fun intersects(other: HomeCell) = page == other.page &&
        x < other.x + other.w && other.x < x + w && y < other.y + other.h && other.y < y + h
}

internal data class HomeLayout(
    val pages: Int, val cells: List<HomeCell>, val columns: Int = 4, val rows: Int = 5,
    val dock: List<String> = emptyList(), val dockVisible: Boolean = true,
) {
    init {
        require(columns in 3..8 && rows in 4..8 && pages in 1..MAX_PAGES && cells.size <= pages * columns * rows)
        require(dock.size <= MAX_DOCK && dock.all(::homeKey))
        require(cells.all { it.valid(columns, rows) && it.page < pages })
        val keys = dock + cells.flatMap { listOf(it.key) + it.folder?.members.orEmpty() }
        require(keys.distinct().size == keys.size)
        require(cells.indices.none { i -> (0 until i).any { cells[it].intersects(cells[i]) } })
    }

    operator fun get(key: String) = cells.firstOrNull { it.key == key }
    fun parent(key: String) = cells.firstOrNull { it.folder?.members?.contains(key) == true }
    fun pinned(key: String) = key in dock || get(key) != null || parent(key) != null

    private fun vacant(cell: HomeCell) = cells.none { it.intersects(cell) }

    fun add(key: String, page: Int, width: Int = 1, height: Int = 1, folder: HomeFolder? = null): HomeLayout? {
        val origin = HomeCell(key, page, 0, 0, width, height, folder)
        if (pinned(key) || !origin.valid(columns, rows) || folder?.members?.any(::pinned) == true) return null
        val order = (listOf(page) + (0 until pages) + pages).distinct()
        for (p in order) {
            if (p >= MAX_PAGES || p > pages) continue
            for (y in 0..rows - height) for (x in 0..columns - width) {
                val cell = origin.copy(page = p, x = x, y = y)
                if (vacant(cell)) return copy(pages = maxOf(pages, p + 1), cells = cells + cell)
            }
        }
        return null
    }

    fun place(cell: HomeCell): HomeLayout? {
        val old = get(cell.key) ?: return null
        if (cell.folder != old.folder || !cell.valid(columns, rows) || cell.page > pages) return null
        val hits = cells.filter { it.key != cell.key && it.intersects(cell) }
        val swap = hits.singleOrNull()?.takeIf {
            it.copy(key = cell.key, folder = cell.folder) == cell && old.w == cell.w && old.h == cell.h
        }
        if (hits.isNotEmpty() && swap == null) return null
        return copy(pages = maxOf(pages, cell.page + 1), cells = cells.map {
            when (it) {
                old -> cell
                swap -> it.copy(page = old.page, x = old.x, y = old.y)
                else -> it
            }
        })
    }

    fun group(source: String, target: String): HomeLayout? {
        val from = get(source) ?: return null
        if (!from.app || from.folder != null) return null
        return dropApp(source, get(target) ?: return null, group = true)
    }

    /** A drawer drop moves the existing pin, even from a folder or the dock. Never
     * search for another free spot or change the original layout on a rejected drop. */
    fun dropApp(source: String, to: HomeCell, group: Boolean): HomeLayout? {
        if (!homeKey(source) || source == HomeGames.RETIRED_STREAM) return null
        val old = get(source)
        if (!group) {
            if (to.key != source || to.folder != null || !to.valid(columns, rows) || to.page > pages) return null
            if (old != null) return if (old.w == to.w && old.h == to.h) place(to) else null
            if (to.w != 1 || to.h != 1 || !vacant(to)) return null
            val rest = remove(source)
            return rest.copy(pages = maxOf(pages, to.page + 1), cells = rest.cells + to)
        }
        if (to == old || !to.app || get(to.key) != to || parent(source) == to) return null
        val members = to.folder?.members ?: listOf(to.key)
        if (members.size >= 24) return null
        val folder = HomeFolder(to.folder?.title ?: "Folder", members + source)
        val key = if (to.folder == null) "@folder/${UUID.randomUUID()}" else to.key
        val rest = remove(source)
        return rest.copy(cells = (rest.cells - to) + to.copy(key = key, folder = folder))
    }

    fun withoutPackage(serial: Long, name: String): HomeLayout {
        val prefix = "android/$serial/$name/"
        val keys = dock + cells.flatMap { it.folder?.members ?: listOf(it.key) }
        return keys.filter { it.startsWith(prefix) }.fold(this) { layout, key -> layout.remove(key) }
    }

    fun remove(key: String) = copy(dock = dock - key, cells = cells.filterNot { it.key == key }.map { cell ->
        val folder = cell.folder ?: return@map cell
        if (key !in folder.members) return@map cell
        val rest = folder.members - key
        if (rest.size == 1) cell.copy(key = rest.single(), folder = null)
        else cell.copy(folder = folder.copy(members = rest))
    })

    fun pinDock(key: String): HomeLayout? =
        if (key in dock) null else placeDock(key, dock.size)

    // Use the final number of slots so opening a gap never shifts the target under the finger.
    fun dockSlot(key: String, fractionFromStart: Float): Int? {
        val count = if (key in dock) dock.size else dock.size + 1
        if (!dockVisible || count > MAX_DOCK || fractionFromStart !in 0f..1f) return null
        return (fractionFromStart * count).toInt().coerceAtMost(count - 1)
    }

    fun dropDock(key: String, slot: Int): HomeLayout? =
        if (dockVisible) placeDock(key, slot) else null

    private fun placeDock(key: String, slot: Int): HomeLayout? {
        if (!homeKey(key) || key == HomeGames.RETIRED_STREAM) return null
        val keys = (dock - key).toMutableList()
        if (keys.size >= MAX_DOCK || slot !in 0..keys.size) return null
        keys.add(slot, key)
        return remove(key).copy(dock = keys, dockVisible = true)
    }

    /** Only promote the unmodified Preview 5 bottom row. Custom positions remain untouched. */
    fun promoteDock(): HomeLayout {
        val keys = HomeLibrary.dock.map { it.key }
        if (dock.isNotEmpty() || keys.withIndex().any { (i, key) -> get(key) != HomeCell(key, 0, i, 4) }) return this
        return copy(cells = cells.filterNot { it.key in keys }, dock = keys)
    }

    fun removeEmptyPage(page: Int): HomeLayout? {
        if (pages == 1 || page !in 0 until pages || cells.any { it.page == page }) return null
        return copy(pages = pages - 1, cells = cells.map { if (it.page > page) it.copy(page = it.page - 1) else it })
    }

    // Keep original positions first, then fit displaced items in descending area order.
    // Never silently discard a tile, shrink a hosted widget or bind a new ID.
    fun regrid(width: Int, height: Int): HomeLayout? {
        if (width !in 3..8 || height !in 4..8) return null
        val resized = cells.map { if (it.key == CLOCK) it.copy(w = minOf(it.w, width)) else it }
        val (kept, moved) = resized.partition { it.valid(width, height) }
        return copy(columns = width, rows = height, cells = kept).fit(moved)
    }

    fun fit(extra: List<HomeCell>): HomeLayout? {
        var next = this
        for (cell in extra.sortedByDescending { it.w * it.h }) {
            next = if (cell.valid(columns, rows) && next.vacant(cell) && !next.pinned(cell.key)) {
                next.copy(pages = maxOf(next.pages, cell.page + 1), cells = next.cells + cell)
            } else next.add(cell.key, cell.page, cell.w, cell.h, cell.folder) ?: return null
        }
        return next
    }

    fun resetApps(pins: List<String>): HomeLayout? {
        val fresh = initial(pins, false).let { if (dock.isEmpty()) it else it.promoteDock() }
        return copy(cells = cells.filterNot { it.app }, dock = fresh.dock).fit(fresh.cells)
    }

    fun encode() = buildString {
        append("v2 $pages $columns $rows $dockVisible")
        dock.forEach { append("\t$it") }
        for (c in cells) {
            append("\n${c.page} ${c.x} ${c.y} ${c.w} ${c.h} ${c.key}")
            c.folder?.let { append("\t${it.title}\t${it.members.joinToString("\t")}") }
        }
    }

    companion object {
        const val MAX_PAGES = 9
        const val MAX_DOCK = 6
        const val CLOCK = "@clock"
        const val BATTERY = "@battery"

        fun initial(pins: List<String>, clock: Boolean): HomeLayout {
            val dock = HomeLibrary.dock.map { it.key }
            return HomeLayout(2, buildList {
                if (clock) add(HomeCell(CLOCK, 0, 0, 0, 4, 2))
                pins.distinct().filter { it !in dock && homeKey(it) }.take(4)
                    .forEachIndexed { i, key -> add(HomeCell(key, 0, i, 3)) }
                dock.forEachIndexed { i, key -> add(HomeCell(key, 0, i, 4)) }
            })
        }

        fun decode(raw: String?): HomeLayout? {
            if (raw == null || raw.length > 512 * 1024) return null
            return runCatching {
                val lines = raw.lines()
                require(lines.size <= 1 + MAX_PAGES * 64)
                val head = lines.first().split('\t')
                val metadata = head.first().split(' ')
                val legacy = metadata.first() == "v1"
                require(if (legacy) metadata.size == 2 && head.size == 1 else metadata.size == 5 && metadata.first() == "v2")
                val cells = lines.drop(1).map { line ->
                    val fields = line.split('\t')
                    val values = fields.first().split(' ', limit = 6)
                    val folder = if (fields.size == 1) null else HomeFolder(fields[1], fields.drop(2))
                    HomeCell(values[5], values[0].toInt(), values[1].toInt(), values[2].toInt(),
                        values[3].toInt(), values[4].toInt(), folder)
                }
                if (legacy) HomeLayout(metadata[1].toInt(), cells)
                else HomeLayout(metadata[1].toInt(), cells, metadata[2].toInt(), metadata[3].toInt(),
                    head.drop(1), metadata[4].toBooleanStrict())
            }.getOrNull()
        }
    }
}
