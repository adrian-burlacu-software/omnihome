package com.phoshdroid.app

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.edit
import com.phoshdroid.app.DirectGame.Graphics
import com.phoshdroid.app.DirectGame.Resolution

internal object GameGraphics {
    private fun prefs(context: Context) = context.getSharedPreferences("steam-graphics", Context.MODE_PRIVATE)

    enum class Compatibility(val wire: String, val label: String) {
        AUTO("auto", "Automatic · recommended Android fixes"),
        STANDARD("standard", "Standard · skip Home fixes"),
        PORTABLE("portable", "Portable file reader"),
        WAYLAND("wayland", "Portable file reader + Wayland");

        companion object {
            fun saved(raw: String?) = entries.firstOrNull { it.wire == raw } ?: AUTO
        }
    }

    fun compatibility(context: Context, id: String) =
        Compatibility.saved(prefs(context).getString("compat/$id", null))

    fun read(context: Context, id: String, displayHz: Float = 0f): Graphics {
        val prefs = prefs(context)
        return Graphics(
            Graphics.resolveCap(prefs.getString("cap/$id", null), displayHz),
            prefs.getBoolean("hud/$id", false),
            Resolution.saved(prefs.getInt("height/$id", Resolution.HD.height)),
        )
    }

    /** A standalone Powder Toy window keeps its own display even if the same
     * Steam app ID also has a saved private game profile. */
    data class Launch(val graphics: Graphics = Graphics(), val compatibility: Compatibility = Compatibility.AUTO)

    fun forLaunch(context: Context, window: String, displayHz: Float): Launch {
        val id = SteamWindow.appId(window)
        if (id == null || window == SteamWindow.POWDER) return Launch()
        return Launch(read(context, id, displayHz), compatibility(context, id))
    }

    data class Upscaling(val enabled: Boolean, val strength: Int) {
        val sharpness get() = strength.coerceIn(0, 100) / 100f
    }

    fun upscaling(context: Context, id: String): Upscaling {
        require(DirectGame.validAppId(id))
        val values = prefs(context)
        return Upscaling(values.getBoolean("apex/$id", true), values.getInt("sharp/$id", 60).coerceIn(0, 100))
    }

    fun show(context: Context, item: HomeItem, colors: HomeTheme): AlertDialog {
        return show(context, requireNotNull(item.steamId), item.name, colors)
    }

    fun show(context: Context, id: String, name: String, colors: HomeTheme,
             showDxvk: Boolean = true, onSaved: (Upscaling) -> Unit = {},
             onPreview: (Upscaling) -> Unit = {}): AlertDialog {
        require(DirectGame.validAppId(id))
        val saved = read(context, id)
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val tint = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(colors.accent, colors.foreground),
        )
        fun radio(key: Int, label: String) = RadioButton(context).apply {
            this.id = key
            text = label
            setTextColor(colors.foreground)
            buttonTintList = tint
            minHeight = pad * 3
        }
        fun checkbox(label: String, checked: Boolean) = CheckBox(context).apply {
            text = label
            setTextColor(colors.foreground)
            buttonTintList = tint
            isChecked = checked
            minHeight = pad * 3
        }
        fun heading(label: String) = TextView(context).apply {
            text = label
            setTextColor(colors.accent)
            typeface = resources.getFont(R.font.jetbrains_mono_bold)
            isAccessibilityHeading = true
        }
        fun note(label: String) = TextView(context).apply {
            text = label
            setTextColor(colors.foreground)
            setPadding(0, 0, 0, pad)
        }
        val sizes = RadioGroup(context).apply {
            addView(radio(Resolution.HD.height, "1280 × 720 · Standard"))
            addView(radio(Resolution.PERFORMANCE.height, "960 × 540 · Performance"))
            check(saved.resolution.height)
        }
        val caps = RadioGroup(context).apply {
            for ((index, cap) in Graphics.choices.withIndex()) {
                val label = when (cap) {
                    "auto" -> "Automatic"
                    "match" -> "Match display"
                    else -> "$cap FPS"
                }
                addView(radio(index + 1, label))
            }
            val choice = prefs(context).getString("cap/$id", null)
            check(Graphics.choices.indexOf(choice).coerceAtLeast(0) + 1)
        }
        val hud = checkbox("Show GPU, FPS and frame times in DXVK", saved.hud)
        val modes = RadioGroup(context).apply {
            for (option in Compatibility.entries) addView(radio(option.ordinal + 100, option.label))
            check(compatibility(context, id).ordinal + 100)
        }
        val scaling = upscaling(context, id)
        val apex = checkbox("Apex SR 2 · Spatial", scaling.enabled)
        val strength = TextView(context).apply { setTextColor(colors.foreground) }
        val sharpness = SeekBar(context).apply {
            minHeight = pad * 3
            thumbTintList = ColorStateList.valueOf(colors.accent)
            progressTintList = thumbTintList
            progressBackgroundTintList = ColorStateList.valueOf(colors.divider)
            max = 100
            progress = scaling.strength
            isEnabled = scaling.enabled
            fun label(percent: Int) {
                strength.text = "Sharpening · $percent%"
                contentDescription = strength.text
            }
            label(progress)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                    label(progress)
                    if (fromUser) onPreview(Upscaling(apex.isChecked, progress))
                }
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        apex.setOnCheckedChangeListener { _, enabled ->
            sharpness.isEnabled = enabled
            onPreview(Upscaling(enabled, sharpness.progress))
        }
        val scroll = ScrollView(context)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, pad)
            addView(heading(if (showDxvk) "Game window · next Play" else "Game window · 1280 × 720"))
            if (showDxvk) {
                addView(sizes)
                addView(note("540p uses 44% fewer pixels. Try it for demanding games or software rendering."))
                addView(heading("Frame limit · next Play"))
                addView(caps)
                addView(note("Match display picks 30 FPS at 60 Hz, 45 at 90 Hz and 40 at 120 Hz. " +
                    "Other displays and Desktop use Automatic."))
            }
            addView(heading("Scaling · live"))
            addView(apex)
            addView(strength)
            addView(sharpness)
            addView(note("Apex SR 2 uses OpenGL ES 3.1 when available. Turn it off for standard scaling."))
            if (!showDxvk) return@apply
            val advanced = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                setPadding(0, pad, 0, 0)
                addView(heading("Windows launch · next Play"))
                addView(modes)
                addView(note("On Adreno, Automatic uses the portable file reader and Wayland with Omdroid " +
                    "GE-Proton ARM64. Switch to Portable file reader for X11 fallback, or Standard to skip Home " +
                    "fixes. Steam launch options still apply." +
                    if (id == "292030") "\n\nAutomatic starts the matching Witcher 3 build in DirectX 12 " +
                        "with a default 60 FPS limit. An existing Steam launcher takes priority." else ""))
                addView(hud)
                addView(note("Without Adreno acceleration, Omdroid GE-Proton uses software rendering " +
                    "(WineD3D). DXVK statistics are unavailable."))
            }
            addView(Button(context).apply {
                text = "Show Windows settings"
                isAllCaps = false
                setTextColor(colors.accent)
                backgroundTintList = null
                if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false
                background = context.homeGlass(colors, HomeGlassTier.CONTROL)
                foreground = context.homeRipple(colors.selection)
                minHeight = pad * 3
                setOnClickListener {
                    val expand = advanced.visibility == View.GONE
                    advanced.visibility = if (expand) View.VISIBLE else View.GONE
                    text = if (expand) "Hide Windows settings" else "Show Windows settings"
                    if (expand) scroll.post { scroll.smoothScrollTo(0, top) }
                }
            })
            addView(advanced)
        }
        var committed = false
        return AlertDialog.Builder(context)
            .setView(scroll.apply { addView(panel) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                committed = true
                prefs(context).edit {
                    if (showDxvk) {
                        putString("compat/$id", Compatibility.entries[modes.checkedRadioButtonId - 100].wire)
                        putInt("height/$id", Resolution.saved(sizes.checkedRadioButtonId).height)
                        putString("cap/$id", Graphics.choices[caps.checkedRadioButtonId - 1])
                        putBoolean("hud/$id", hud.isChecked)
                    }
                    putBoolean("apex/$id", apex.isChecked)
                    putInt("sharp/$id", sharpness.progress)
                }
                onSaved(Upscaling(apex.isChecked, sharpness.progress))
            }.showHome(name, colors).apply {
                setOnDismissListener { if (!committed) onPreview(scaling) }
            }
    }
}
