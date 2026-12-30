package com.phoshdroid.app

import android.content.Context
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

internal object GameGraphics {
    private fun prefs(context: Context) = context.getSharedPreferences("steam-graphics", Context.MODE_PRIVATE)

    enum class Compatibility(val wire: String, val label: String) {
        AUTO("auto", "Automatic · use matching game fixes"),
        STANDARD("standard", "Standard · skip Home fixes"),
        PORTABLE("portable", "Portable file reader"),
        WAYLAND("wayland", "Portable file reader + Wayland");

        companion object {
            fun saved(raw: String?) = entries.firstOrNull { it.wire == raw } ?: AUTO
        }
    }

    fun compatibility(context: Context, id: String) =
        Compatibility.saved(prefs(context).getString("compat/$id", null))

    fun read(context: Context, id: String): Graphics {
        val prefs = prefs(context)
        return Graphics(prefs.getString("cap/$id", null)?.takeIf { it in Graphics.caps } ?: "auto",
            prefs.getBoolean("hud/$id", false))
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
             showDxvk: Boolean = true, onSaved: (Upscaling) -> Unit = {}): AlertDialog {
        require(DirectGame.validAppId(id))
        val saved = read(context, id)
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val caps = RadioGroup(context)
        for ((index, cap) in Graphics.caps.withIndex()) {
            caps.addView(RadioButton(context).apply {
                this.id = index + 1
                text = if (cap == "auto") "Automatic" else "$cap FPS"
                setTextColor(colors.foreground)
                minHeight = pad * 3
            })
        }
        caps.check(Graphics.caps.indexOf(saved.cap) + 1)
        val hud = CheckBox(context).apply {
            text = "Show GPU, FPS and frame times in DXVK"
            setTextColor(colors.foreground)
            isChecked = saved.hud
            minHeight = pad * 3
        }
        val modes = RadioGroup(context)
        for (option in Compatibility.entries) {
            modes.addView(RadioButton(context).apply {
                this.id = option.ordinal + 100
                text = option.label
                setTextColor(colors.foreground)
                minHeight = pad * 3
            })
        }
        modes.check(compatibility(context, id).ordinal + 100)
        val scaling = upscaling(context, id)
        val apex = CheckBox(context).apply {
            text = "Apex SR 2 · Spatial"
            setTextColor(colors.foreground)
            isChecked = scaling.enabled
            minHeight = pad * 3
        }
        val strength = TextView(context).apply { setTextColor(colors.foreground) }
        val sharpness = SeekBar(context).apply {
            minHeight = pad * 3
            max = 100
            progress = scaling.strength
            isEnabled = scaling.enabled
            fun label(percent: Int) {
                strength.text = "Sharpening · $percent%"
                contentDescription = strength.text
            }
            label(progress)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) = label(progress)
                override fun onStartTrackingTouch(bar: SeekBar) = Unit
                override fun onStopTrackingTouch(bar: SeekBar) = Unit
            })
        }
        apex.setOnCheckedChangeListener { _, enabled -> sharpness.isEnabled = enabled }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, pad)
            addView(TextView(context).apply {
                text = "Game window · 1280 × 720"
                setTextColor(colors.accent)
            })
            addView(apex)
            addView(strength)
            addView(sharpness)
            addView(TextView(context).apply {
                text = "Android enlarges the picture to fit. Apex SR 2 uses OpenGL ES 3.1 when available. " +
                    "Turn it off for standard scaling."
                setTextColor(colors.foreground)
                setPadding(0, 0, 0, pad)
            })
            if (!showDxvk) return@apply
            addView(TextView(context).apply {
                text = "Windows launch · next Play"
                setTextColor(colors.accent)
            })
            addView(modes)
            addView(TextView(context).apply {
                text = "Requires Omdroid GE-Proton ARM64 selected in Steam and Adreno graphics. " +
                    "Try the portable reader if startup stalls, or Wayland for display issues. " +
                    "Steam launch options still apply." +
                    if (id == "292030") "\n\nAutomatic starts the matching Witcher 3 build in DirectX 12 " +
                        "with a 60 FPS limit. An existing Steam launcher takes priority." else ""
                setTextColor(colors.foreground)
                setPadding(0, 0, 0, pad)
            })
            addView(TextView(context).apply {
                text = "DXVK and DirectX 12 frame limit"
                setTextColor(colors.accent)
            })
            addView(caps)
            addView(hud)
            addView(TextView(context).apply {
                text = "Applies on the next Play with Omdroid GE-Proton. Software rendering uses WineD3D."
                setTextColor(colors.foreground)
            })
        }
        return AlertDialog.Builder(context)
            .setView(ScrollView(context).apply { addView(panel) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                prefs(context).edit {
                    if (showDxvk) {
                        putString("compat/$id", Compatibility.entries[modes.checkedRadioButtonId - 100].wire)
                        putString("cap/$id", Graphics.caps[caps.checkedRadioButtonId - 1])
                        putBoolean("hud/$id", hud.isChecked)
                    }
                    putBoolean("apex/$id", apex.isChecked)
                    putInt("sharp/$id", sharpness.progress)
                }
                onSaved(Upscaling(apex.isChecked, sharpness.progress))
            }.showHome(name, colors)
    }
}
