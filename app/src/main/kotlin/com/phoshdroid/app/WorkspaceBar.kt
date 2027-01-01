package com.phoshdroid.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.phoshdroid.app.proot.ProotService
import com.termux.x11.MainActivity

internal object WorkspaceBar {
    @SuppressLint("SetTextI18n")
    fun install(activity: Activity, parent: LinearLayout) {
        val row = LinearLayout(activity).apply {
            setBackgroundColor(activity.getColor(R.color.tf_surface_variant))
        }
        fun action(label: String, weight: Float = 1f, click: (TextView) -> Unit) {
            row.addView(TextView(activity).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = activity.resources.getFont(R.font.jetbrains_mono)
                setTextColor(activity.getColor(R.color.tf_on_surface))
                setOnClickListener { click(this) }
                isFocusable = true
            }, LinearLayout.LayoutParams(0, (48 * activity.resources.displayMetrics.density).toInt(), weight))
        }
        action("Terminal") {
            activity.startActivity(Intent(activity, WorkspaceTerminalActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        action("Browser") { browser(activity) }
        action("Desktop") { WorkspaceRouting.open(activity) }
        action("⋮", .5f) { anchor ->
            val popup = PopupMenu(activity, anchor)
            fun item(label: String, choice: () -> Unit) = popup.menu.add(label).setOnMenuItemClickListener { choice(); true }
            item("Workspace") { activity.startActivity(Intent(activity, WorkspaceActivity::class.java)) }
            item("Touch desktop here (this launch)") { WorkspaceRouting.open(activity, touch = true, here = true) }
            item("Full desktop here (this launch)") { WorkspaceRouting.open(activity, here = true) }
            item("Open automatically when docked") {
                WorkspaceRouting.setAuto(activity, !WorkspaceRouting.auto(activity))
            }.apply { isCheckable = true; isChecked = WorkspaceRouting.auto(activity) }
            if (ProotService.isDesktopRunning()) item("Close Desktop") {
                AlertDialog.Builder(activity).setTitle("Close Desktop?")
                    .setMessage("Unsaved windows will close. Agent and Phone Terminal will keep running.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Close Desktop") { _, _ ->
                        ProotService.stop(activity)
                        MainActivity.getInstance()?.finish()
                    }.show()
            }
            item("Desktop settings") {
                activity.startActivity(Intent(activity, LauncherActivity::class.java)
                    .setAction(LauncherActivity.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            popup.show()
        }
        parent.addView(row, parent.indexOfChild(parent.findViewById(R.id.headerDivider)) + 1)
    }

    @SuppressLint("SetTextI18n")
    private fun browser(activity: Activity) {
        val field = EditText(activity).apply {
            hint = "Search or enter a web address"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
        }
        val dialog = AlertDialog.Builder(activity).setTitle("Android browser").setView(field)
            .setPositiveButton("Open", null).setNegativeButton("Cancel", null).show()
        fun go() {
            val text = field.text.toString().trim()
            if (text.isEmpty()) return
            val link = when {
                text.startsWith("https://") || text.startsWith("http://") -> text
                text.contains('.') && !text.contains(' ') -> "https://$text"
                else -> "https://www.google.com/search?q=" + Uri.encode(text)
            }
            val uri = Uri.parse(link)
            if (uri.host.isNullOrEmpty()) { field.error = "Enter a web address"; return }
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE))
                dialog.dismiss()
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(activity, "No browser available", Toast.LENGTH_SHORT).show()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { go() }
        field.setOnEditorActionListener { _, _, _ -> go(); true }
        field.requestFocus()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    }
}
