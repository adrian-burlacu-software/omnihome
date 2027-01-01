package com.phoshdroid.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** One private document per shortcut. The browser owns navigation, authentication and permissions. */
@Suppress("DEPRECATION")
class HomeWebActivity : AppCompatActivity() {
    private lateinit var site: HomeWebApps.Target
    private var opened = false
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.data?.lastPathSegment.orEmpty()
        val target = HomeWebApps.target(id)
        if (target == null || intent.action != Intent.ACTION_VIEW || intent.data != document(id)) {
            finishAndRemoveTask()
            return
        }
        site = target
        title = site.title
        setTaskDescription(ActivityManager.TaskDescription(site.title, R.mipmap.ic_launcher))
        opened = savedInstanceState?.getBoolean(OPENED) == true
        setContentView(TextView(this).apply {
            text = site.title
            textSize = 20f
            gravity = Gravity.CENTER
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A browser that opened its own task may have left only our root in Recents.
        if (intent.data == this.intent.data && intent.action == Intent.ACTION_VIEW) opened = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(OPENED, opened)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (isFinishing) return
        // Returning from a closed tab should go back to Home, without relaunching the site.
        if (opened) {
            finishAndRemoveTask()
        } else if (dialog?.isShowing != true) {
            runCatching { chooseBrowser() }.onFailure { unavailable() }
        }
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun chooseBrowser() {
        // Resolve general-purpose HTTPS browsers locally. A site's native deep-link handler
        // must not intercept the launch, and this lookup URI is never sent to a browser.
        val query = Intent(Intent.ACTION_VIEW, Uri.parse("https://omdroid.invalid/"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val flags = PackageManager.MATCH_DEFAULT_ONLY
        val choices = packageManager.queryIntentActivities(query, flags or PackageManager.MATCH_ALL or PackageManager.GET_RESOLVED_FILTER)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != packageName && it.filter?.countDataAuthorities() == 0 }
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
        val preferred = packageManager.resolveActivity(query, flags)?.activityInfo?.packageName
        val browser = choices.firstOrNull { it.packageName == preferred } ?: choices.singleOrNull()
        when {
            choices.isEmpty() -> unavailable()
            browser != null -> launch(browser)
            else -> {
                val labels = choices.map { "${it.loadLabel(packageManager)}\n${it.packageName}" }
                dialog = prompt("Choose a browser")
                    .setItems(labels.toTypedArray()) { _, index -> launch(choices[index]) }
                    .show()
            }
        }
    }

    private fun launch(browser: ApplicationInfo) {
        val pkg = browser.packageName
        runCatching {
            val url = site.url
            if (url == null) {
                // The Android browser shortcut opens the app without supplying a destination.
                val main = checkNotNull(packageManager.getLaunchIntentForPackage(pkg))
                startActivity(main)
                finishAndRemoveTask()
                return
            }
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(pkg)
            val customTabs = packageManager.queryIntentServices(Intent(TABS_SERVICE).setPackage(pkg), 0)
                .any { it.serviceInfo.exported }
            if (customTabs) {
                // Standard sessionless Custom Tab. Leave browser chrome, cookie policy and TLS
                // handling untouched. No NEW_TASK flag so the tab can sit above this document.
                view.putExtras(Bundle().apply { putBinder(TABS_SESSION, null) })
                startActivity(view)
                opened = true
            } else {
                dialog = prompt(site.title)
                    .setMessage("${browser.loadLabel(packageManager)} can open this site in a regular browser tab.")
                    .setPositiveButton("Open in browser") { _, _ ->
                        runCatching { startActivity(view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            .onSuccess { finishAndRemoveTask() }.onFailure { unavailable() }
                    }
                    .show()
            }
        }.onFailure { unavailable() }
    }

    private fun prompt(label: String) = AlertDialog.Builder(this)
        .setTitle(label)
        .setNegativeButton("Close") { _, _ -> finishAndRemoveTask() }
        .setOnCancelListener { finishAndRemoveTask() }

    private fun unavailable() {
        dialog = prompt(site.title)
            .setMessage("No browser available. Install or enable an Android browser and try again.")
            .show()
    }

    companion object {
        private const val OPENED = "opened"
        private const val TABS_SERVICE = "android.support.customtabs.action.CustomTabsService"
        private const val TABS_SESSION = "android.support.customtabs.extra.SESSION"

        private fun document(id: String): Uri =
            Uri.Builder().scheme("omdroid").authority("web").appendPath(id).build()

        fun open(activity: Activity, desktopId: String) {
            require(HomeWebApps.supports(desktopId))
            val request = Intent(activity, HomeWebActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(document(desktopId))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            // Launching intoExisting again clears activities above the root. Prefer bringing
            // the exact existing task forward so a live tab keeps its navigation history.
            val tasks = runCatching { activity.getSystemService(ActivityManager::class.java).appTasks }
                .getOrDefault(emptyList())
            for (task in tasks) {
                runCatching {
                    val info = task.taskInfo ?: return@runCatching
                    val base = info.baseIntent
                    if (info.numActivities > 1 && base.component == request.component &&
                        base.data == request.data && base.action == Intent.ACTION_VIEW) {
                        task.moveToFront()
                        return
                    }
                }
            }
            activity.startActivity(request)
        }
    }
}
