package com.phoshdroid.app.home

/** Where an app on the home screen lives. */
enum class AppSource { ANDROID, LINUX }

/** Which apps the grid shows. */
enum class HomeFilter { ALL, FAVORITES, ANDROID, LINUX }

/**
 * One entry of the home screen grid, Android or Linux, without any Android framework type, so the
 * ordering and filtering below stay pure.
 *
 * [key] is stable across reloads and unique across both worlds: `android:<package>/<activity>#<user>`
 * or `linux:<desktop-id>`. Favorites and hidden apps are stored by it.
 */
data class HomeApp(
    val key: String,
    val label: String,
    val source: AppSource,
    /** Extra words the search also matches: package name, Linux keywords and categories. */
    val searchTerms: List<String> = emptyList(),
) {
    companion object {
        fun androidKey(
            packageName: String,
            activity: String,
            userSerial: Long,
        ) = "android:$packageName/$activity#$userSerial"

        fun linuxKey(desktopId: String) = "linux:$desktopId"
    }
}

object HomeAppList {
    /**
     * The grid's content: filtered by [filter], [query] and the hidden set, favorites first, then
     * alphabetical with Android before Linux for equal names (a Linux build of an Android app is
     * then the second of the pair).
     */
    fun visible(
        apps: List<HomeApp>,
        filter: HomeFilter,
        query: String,
        favorites: Set<String>,
        hidden: Set<String>,
        showHidden: Boolean,
    ): List<HomeApp> {
        val q = query.trim().lowercase()
        return apps
            .asSequence()
            .filter { showHidden || it.key !in hidden }
            .filter {
                when (filter) {
                    HomeFilter.ALL -> true
                    HomeFilter.FAVORITES -> it.key in favorites
                    HomeFilter.ANDROID -> it.source == AppSource.ANDROID
                    HomeFilter.LINUX -> it.source == AppSource.LINUX
                }
            }.filter { q.isEmpty() || matches(it, q) }
            .sortedWith(
                compareBy<HomeApp>({ it.key !in favorites }, { rank(it, q) }, { it.label.lowercase() }, { it.source }),
            ).toList()
    }

    private fun matches(
        app: HomeApp,
        q: String,
    ): Boolean = app.label.lowercase().contains(q) || app.searchTerms.any { it.lowercase().contains(q) }

    /** With a query, names that start with it come before names that only contain it. */
    private fun rank(
        app: HomeApp,
        q: String,
    ): Int =
        when {
            q.isEmpty() -> 0
            app.label.lowercase().startsWith(q) -> 0
            app.label.lowercase().split(' ', '-', '_').any { it.startsWith(q) } -> 1
            else -> 2
        }
}
