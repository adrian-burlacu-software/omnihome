package com.phoshdroid.app

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.text.TextUtils
import android.util.SizeF
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.scale
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class HomeWidgetSpec(
    val label: String, val width: Int, val height: Int,
    val minWidth: Int, val minHeight: Int, val maxWidth: Int, val maxHeight: Int,
    val reconfigurable: Boolean,
)

/** Resolve one grid axis. Android supplies provider dimensions in pixels, target sizes in cells. */
internal data class WidgetSpan(val initial: Int, val min: Int, val max: Int) {
    companion object {
        fun resolve(
            count: Int, cellPx: Float, padding: Int, target: Int, preferredPx: Int,
            minPx: Int, maxPx: Int, resizable: Boolean,
        ): WidgetSpan {
            fun cells(px: Int) = ceil((px.toDouble() + padding) / cellPx.coerceAtLeast(1f))
                .toInt().coerceIn(1, count)

            val preferred = if (target in 1..count) target else cells(preferredPx)
            if (!resizable) return WidgetSpan(preferred, preferred, preferred)
            // Android already substitutes the preferred dimension for missing metadata.
            // An explicit zero (e.g. Clock) permits shrinking to a single cell.
            val minimum = minOf(cells(minPx.coerceAtLeast(0)), preferred)
            val maximum = if (maxPx > 0) {
                ((maxPx.toDouble() + padding) / cellPx.coerceAtLeast(1f)).toInt().coerceIn(minimum, count)
            } else count
            return WidgetSpan(preferred.coerceIn(minimum, maximum), minimum, maximum)
        }
    }
}

/** A single host ID survives process death. HomeLayout owns the IDs of all placed widgets. */
internal class HomeWidgets(
    private val activity: HomeActivity,
    private val grid: () -> HomeLayout,
    private val onAdded: (Int, HomeWidgetSpec) -> Boolean,
    private val onError: (String) -> Unit,
) : DefaultLifecycleObserver {
    private val host by lazy { AppWidgetHost(activity, HOST_ID) }
    private val manager by lazy { AppWidgetManager.getInstance(activity) }
    private val density get() = activity.resources.displayMetrics.density
    private var picker: AlertDialog? = null
    private var loading: Job? = null
    private var pending: Pending? = null

    private data class Pending(
        val id: Int, val provider: String, val cellWidth: Int, val cellHeight: Int, val configuring: Boolean,
    ) {
        // Separate transactions so a late result cannot approve a different widget.
        val requestCode get() = 0x4000 + (id and 0x1fff) * 2 + if (configuring) 1 else 0

        fun save() = Bundle().apply {
            putInt("id", id)
            putString("provider", provider)
            putInt("width", cellWidth)
            putInt("height", cellHeight)
            putBoolean("configuring", configuring)
        }
    }

    init {
        activity.savedStateRegistry.registerSavedStateProvider(STATE) { pending?.save() ?: Bundle() }
        activity.lifecycle.addObserver(this)
    }

    /** Called once after loading the layout. Preserve a binding in progress across a fold. */
    fun reconcile(ids: Set<Int>) {
        activity.savedStateRegistry.consumeRestoredStateForKey(STATE)?.let { state ->
            val id = state.getInt("id")
            val provider = state.getString("provider")
            if (id > 0 && id !in ids && provider != null) {
                pending = Pending(id, provider, state.getInt("width"), state.getInt("height"), state.getBoolean("configuring"))
            }
        }
        // A process may have died after allocation or after removing a tile from disk.
        runCatching { host.appWidgetIds }.getOrNull()?.forEach { id ->
            if (id !in ids && id != pending?.id) remove(id)
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        runCatching { host.startListening() }
    }

    override fun onStop(owner: LifecycleOwner) {
        loading?.cancel()
        runCatching { host.stopListening() }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        picker?.dismiss()
        if (activity.isFinishing) cancelPending()
    }

    fun remove(id: Int) {
        runCatching { host.deleteAppWidgetId(id) }
    }

    fun view(id: Int): AppWidgetHostView? = runCatching {
        val info = manager.getAppWidgetInfo(id) ?: return null
        host.createView(activity, id, info).apply {
            addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
                val width = r - l
                val height = b - t
                if (width > 0 && height > 0 && (width != oldR - oldL || height != oldB - oldT)) {
                    // The framework subtracts the host view's padding from the size in dp.
                    val size = SizeF(width / density, height / density)
                    runCatching { updateAppWidgetSize(Bundle(), listOf(size)) }
                }
            }
        }
    }.getOrNull()

    fun spec(id: Int, cellWidthDp: Int, cellHeightDp: Int): HomeWidgetSpec? = runCatching {
        manager.getAppWidgetInfo(id)?.dimensions(cellWidthDp, cellHeightDp)
    }.getOrNull()

    private fun AppWidgetProviderInfo.dimensions(cellWidth: Int, cellHeight: Int): HomeWidgetSpec {
        val padding = AppWidgetHostView.getDefaultPaddingForWidget(activity, provider, null)
        val horizontal = WidgetSpan.resolve(
            grid().columns, cellWidth * density, padding.left + padding.right,
            targetCellWidth, minWidth, minResizeWidth, maxResizeWidth, resizeMode and AppWidgetProviderInfo.RESIZE_HORIZONTAL != 0,
        )
        val vertical = WidgetSpan.resolve(
            grid().rows, cellHeight * density, padding.top + padding.bottom,
            targetCellHeight, minHeight, minResizeHeight, maxResizeHeight, resizeMode and AppWidgetProviderInfo.RESIZE_VERTICAL != 0,
        )
        val title = loadLabel(activity.packageManager)?.trim().orEmpty().ifBlank { provider.packageName }
        return HomeWidgetSpec(
            title, horizontal.initial, vertical.initial,
            horizontal.min, vertical.min, horizontal.max, vertical.max,
            configure != null && widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_RECONFIGURABLE != 0,
        )
    }

    private data class Choice(
        val info: AppWidgetProviderInfo, val spec: HomeWidgetSpec, val app: String, val icon: HomeTileIcon?,
    ) {
        override fun toString() = spec.label
    }

    @Suppress("DEPRECATION")
    private fun AppWidgetProviderInfo.choice(cellWidth: Int, cellHeight: Int): Choice {
        val pm = activity.packageManager
        val appInfo = runCatching { pm.getApplicationInfo(provider.packageName, 0) }.getOrNull()
        val app = appInfo?.let {
            runCatching { pm.getApplicationLabel(it).toString() }.getOrNull()
        } ?: provider.packageName
        val rawIcon = runCatching { loadIcon(activity, 0) }.getOrNull()
        val iconRes = icon.takeIf { it != 0 } ?: appInfo?.icon ?: 0
        val squared = HomeIconShape.squareAndroidIcon(
            packageManager = pm,
            applicationInfo = appInfo,
            iconRes = iconRes,
            primaryDrawable = rawIcon,
            resources = activity.resources,
            sidePx = (42 * density).roundToInt().coerceAtLeast(96),
        )
        return Choice(this, dimensions(cellWidth, cellHeight), app, squared)
    }

    fun pick(cellWidthDp: Int, cellHeightDp: Int) {
        picker?.dismiss()
        loading?.cancel()
        loading = activity.lifecycleScope.launch {
            val choices = withContext(Dispatchers.IO) {
                runCatching { manager.installedProviders }.getOrDefault(emptyList()).mapNotNull { info ->
                    if (info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER != 0 ||
                        info.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN == 0
                    ) return@mapNotNull null
                    runCatching { info.choice(cellWidthDp, cellHeightDp) }.getOrNull()
                }.sortedWith(compareBy({ it.app.lowercase() }, { it.spec.label.lowercase() }))
            }
            if (choices.isEmpty()) {
                onError("No Android widgets available on this device.")
                return@launch
            }
            val builder = AlertDialog.Builder(activity)
            val adapter = object : ArrayAdapter<Choice>(builder.context, android.R.layout.simple_list_item_1, choices) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = super.getView(position, convertView, parent) as TextView
                    val (_, spec, app, icon) = choices[position]
                    val size = (42 * density).roundToInt()
                    val pad = (5 * density).roundToInt()
                    val drawable = icon?.copy(activity.resources)?.let { tile ->
                        if (tile.fullBleed) {
                            tile.drawable
                        } else {
                            LayerDrawable(arrayOf(
                                activity.homeGlass(activity.palette, HomeGlassTier.TILE),
                                InsetDrawable(tile.drawable, pad),
                            ))
                        }
                    }
                    drawable?.setBounds(0, 0, size, size)
                    row.setCompoundDrawablesRelative(drawable, null, null, null)
                    row.compoundDrawablePadding = (14 * density).roundToInt()
                    row.isSingleLine = false
                    row.layoutParams?.height = ViewGroup.LayoutParams.WRAP_CONTENT
                    row.minimumHeight = (88 * density).roundToInt()
                    // Load only visible providers. Recycled rows must not inherit an old preview.
                    val choice = choices[position]
                    row.tag = choice
                    if (choice.info.previewImage != 0) activity.lifecycleScope.launch {
                        val image = withContext(Dispatchers.IO) {
                            runCatching { choice.info.loadPreviewImage(activity, 0) }.getOrNull()
                        } ?: return@launch
                        if (row.tag !== choice || !row.isAttachedToWindow) return@launch
                        val scale = minOf(90 * density / image.intrinsicWidth.coerceAtLeast(1),
                            72 * density / image.intrinsicHeight.coerceAtLeast(1))
                        image.setBounds(0, 0, (image.intrinsicWidth * scale).roundToInt().coerceAtLeast(1),
                            (image.intrinsicHeight * scale).roundToInt().coerceAtLeast(1))
                        row.setCompoundDrawablesRelative(image, null, null, null)
                    }
                    row.maxLines = 2
                    row.ellipsize = TextUtils.TruncateAt.END
                    row.setTextColor(activity.palette.foreground)
                    row.textSize = 15f
                    row.text = androidx.core.text.buildSpannedString {
                        append("${spec.label}  ·  ${spec.width} × ${spec.height}\n")
                        scale(0.85f) { append(app) }
                    }
                    return row
                }
            }
            picker = builder
                .setAdapter(adapter) { _, index -> bind(choices[index].info, cellWidthDp, cellHeightDp) }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { if (it == picker) picker = null }
                .showHome("Android widgets", activity.palette)
        }
    }

    @Suppress("DEPRECATION") // Configuration and binding share the framework's result pathway.
    private fun bind(info: AppWidgetProviderInfo, cellWidth: Int, cellHeight: Int) {
        cancelPending()
        runCatching {
            val id = host.allocateAppWidgetId()
            check(id != AppWidgetManager.INVALID_APPWIDGET_ID)
            val request = Pending(id, info.provider.flattenToString(), cellWidth, cellHeight, false)
            pending = request
            val options = Bundle().apply {
                putInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
            }
            if (manager.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, options)) {
                complete(request)
            } else {
                val consent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options)
                activity.startActivityForResult(consent, request.requestCode)
            }
        }.onFailure { failed() }
    }

    fun handleResult(requestCode: Int, resultCode: Int): Boolean {
        if (requestCode == RECONFIGURE) return true
        val request = pending ?: return false
        if (requestCode != request.requestCode) return false
        if (resultCode != Activity.RESULT_OK) cancelPending()
        else runCatching { complete(request) }.onFailure { failed() }
        return true
    }

    private fun complete(request: Pending) {
        // Only accept the ID we allocated and the provider Android actually bound to it.
        val info = checkNotNull(manager.getAppWidgetInfo(request.id))
        check(info.provider.flattenToString() == request.provider)
        val spec = info.dimensions(request.cellWidth, request.cellHeight)
        val optional = spec.reconfigurable &&
            info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (!request.configuring && info.configure != null && !optional) {
            val setup = request.copy(configuring = true)
            pending = setup
            host.startAppWidgetConfigureActivityForResult(activity, setup.id, 0, setup.requestCode, null)
        } else {
            if (!onAdded(request.id, spec)) remove(request.id)
            pending = null
        }
    }

    fun configure(id: Int) {
        // Reconfiguring an existing tile must never release its ID on cancellation.
        runCatching { host.startAppWidgetConfigureActivityForResult(activity, id, 0, RECONFIGURE, null) }
            .onFailure { onError("Widget settings unavailable.") }
    }

    private fun cancelPending() {
        pending?.let { remove(it.id) }
        pending = null
    }

    private fun failed() {
        cancelPending()
        onError("Could not add this widget.")
    }

    private companion object {
        const val HOST_ID = 1
        const val RECONFIGURE = 0x3000
        const val STATE = "home.widget.pending"
    }
}
