package com.phoshdroid.app

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.Xml
import org.xmlpull.v1.XmlPullParser

/** Read only appfilter data and drawable resources. No package code or external intents. */
internal class HomeIcons private constructor(
    private val resources: Resources, private val pack: String, private val mapping: Map<String, String>,
) {
    @SuppressLint("DiscouragedApi")
    fun icon(key: String, override: String?): Drawable? = runCatching {
        val component = ComponentName.unflattenFromString(key.substringAfter("android/").substringAfter('/'))
        val name = override ?: component?.let {
            mapping[it.flattenToString()] ?: mapping[it.flattenToShortString()]
        } ?: return null
        val id = resources.getIdentifier(name, "drawable", pack)
        if (id == 0) null else resources.getDrawable(id, null)
    }.getOrNull()

    fun tileIcon(
        key: String,
        override: String?,
        targetResources: Resources,
        sidePx: Int = HomeIconShape.iconSidePx(targetResources.displayMetrics.density),
    ): HomeTileIcon? {
        val raw = icon(key, override) ?: return null
        return HomeIconShape.square(targetResources, raw, sidePx) ?: HomeTileIcon(raw, fullBleed = false)
    }

    val names by lazy { mapping.values.distinct().sorted() }

    companion object {
        @Suppress("DEPRECATION")
        fun available(context: Context): Map<String, String> {
            val pm = context.packageManager
            return listOf("org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme")
                .flatMap { pm.queryIntentActivities(Intent(it), 0) }
                .associate { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        }

        @SuppressLint("DiscouragedApi")
        fun read(context: Context, pkg: String): HomeIcons? = runCatching {
            if (pkg !in available(context)) return null
            val res = context.packageManager.getResourcesForApplication(pkg)
            val id = res.getIdentifier("appfilter", "xml", pkg)
            val map = mutableMapOf<String, String>()
            val valid = Regex("[a-zA-Z0-9_]{1,180}")
            fun parse(parser: XmlPullParser) {
                repeat(150000) {
                    when (parser.next()) {
                        XmlPullParser.END_DOCUMENT -> return
                        XmlPullParser.START_TAG -> if (parser.name == "item") {
                            val component = parser.getAttributeValue(null, "component")
                                ?.removePrefix("ComponentInfo{")?.removeSuffix("}") ?: return@repeat
                            val name = parser.getAttributeValue(null, "drawable") ?: return@repeat
                            if (component.length <= 512 && valid.matches(name)) map[component] = name
                        }
                    }
                }
            }
            if (id != 0) res.getXml(id).use { parse(it) }
            else res.assets.open("appfilter.xml").buffered().use { stream ->
                parse(Xml.newPullParser().apply { setInput(stream, "UTF-8") })
            }
            if (map.isEmpty()) null else HomeIcons(res, pkg, map)
        }.getOrNull()
    }
}
