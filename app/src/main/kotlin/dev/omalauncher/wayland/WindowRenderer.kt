package dev.omalauncher.wayland

import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.Choreographer
import android.view.Display
import androidx.annotation.AnyThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

data class Layer(
    val surface: Surface,
    val store: PixelStore?,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val scale: Float,
    val inPopup: Boolean,
)

data class SurfaceHit(
    val surface: Surface,
    val x: Float,
    val y: Float,
    val inPopup: Boolean = false,
    val scale: Float = 1f,
)

/** Some Linux apps can't get as small as a phone screen: a minimum size wider than a phone, a big dialog. */
internal fun fitScale(
    w: Int,
    h: Int,
    viewW: Int,
    viewH: Int,
): Float = if (w <= 0 || h <= 0 || viewW <= 0 || viewH <= 0) 1f else minOf(1f, viewW.toFloat() / w, viewH.toFloat() / h)

/** Android viewport in physical pixels. Game geometry stays in guest units. */
internal data class GameViewport(val x: Int, val y: Int, val width: Int, val height: Int, val scale: Float) {
    fun contains(px: Float, py: Float) = px >= x && py >= y && px < x + width && py < y + height

    companion object {
        fun fit(w: Int, h: Int, viewW: Int, viewH: Int): GameViewport {
            if (w <= 0 || h <= 0 || viewW <= 0 || viewH <= 0) return GameViewport(0, 0, viewW, viewH, 1f)
            val scale = minOf(viewW.toFloat() / w, viewH.toFloat() / h)
            val width = (w * scale).roundToInt().coerceIn(1, viewW)
            val height = (h * scale).roundToInt().coerceIn(1, viewH)
            return GameViewport((viewW - width) / 2, (viewH - height) / 2, width, height, scale)
        }
    }
}

private fun whole(
    rect: IntArray,
    out: IntArray,
): Int {
    rect.copyInto(out, 0, 0, 4)
    return 1
}

internal fun uncovered(
    rect: IntArray,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    out: IntArray,
): Int {
    val (l, t, r, b) = rect
    val cl = maxOf(left, l)
    val ct = maxOf(top, t)
    val cr = minOf(right, r)
    val cb = minOf(bottom, b)
    if (cl >= cr || ct >= cb) return whole(rect, out)
    var n = put(out, 0, l, t, r, ct)
    n = put(out, n, l, ct, cl, cb)
    n = put(out, n, cr, ct, r, cb)
    return put(out, n, l, cb, r, b)
}

private fun put(
    out: IntArray,
    n: Int,
    x0: Int,
    y0: Int,
    x1: Int,
    y1: Int,
): Int {
    if (x0 >= x1 || y0 >= y1) return n
    out[n * 4] = x0
    out[n * 4 + 1] = y0
    out[n * 4 + 2] = x1
    out[n * 4 + 3] = y1
    return n + 1
}

class WindowRenderer(
    private val server: WaylandServer,
    private val window: XdgToplevel,
    private val translucent: Boolean = false,
    private val display: () -> Display? = { null },
    private val game: Boolean = false,
    private val powerManager: PowerManager? = null,
    private val onFirstFrame: () -> Unit = {},
) {
    // Surface attachment and thermal events run on the UI thread. Only the
    // render thread advances a pacer. Publish a new one when its rate changes.
    @Volatile private var pacer = FramePacer(LINUX_APP_FPS)
    private val pacing = GamePacing()
    private var target: android.view.Surface? = null
    private var listener: PowerManager.OnThermalStatusChangedListener? = null
    var presentationFps = LINUX_APP_FPS
        private set
    var gameFps = LINUX_APP_FPS
        set(value) {
            field = value
            if (game) updateRate()
        }
    var gameMode: Int? = null
        set(value) {
            if (field == value) return
            field = value
            pacing.updateGameMode(value)
            if (game) updateRate()
        }

    private fun updateRate(newTarget: Boolean = false) {
        val rate = pacing.rate(gameFps)
        if (rate != presentationFps) {
            presentationFps = rate
            pacer = FramePacer(rate)
        } else if (!newTarget) return
        hint(rate)
    }

    private fun hint(rate: Int) {
        val surface = target ?: return
        // This is a preference. Pacing still applies when the OS ignores it.
        try {
            if (surface.isValid) surface.setFrameRate(
                rate.toFloat(), android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                android.view.Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
            )
        } catch (_: RuntimeException) {
            // An external Surface can be revoked before its detach arrives.
        }
    }

    private fun watchThermals() {
        val power = powerManager ?: return
        if (listener != null) return
        val callback = object : PowerManager.OnThermalStatusChangedListener {
            override fun onThermalStatusChanged(status: Int) {
                if (listener !== this) return
                pacing.updateThermal(status)
                updateRate()
            }
        }
        try {
            power.addThermalStatusListener(callback)
            listener = callback
        } catch (_: RuntimeException) {
            // Thermal reports are optional on some devices.
        }
    }

    private var vsyncPeriod = 1_000_000_000L / 60
    private var periodRead = Long.MIN_VALUE / 2

    private val thread = HandlerThread("wl-render").apply { start() }
    private val handler = Handler(thread.looper)
    private var choreographer: Choreographer? = null
    private val frameRequested = AtomicBoolean(false)

    private val lifecycleLock = ReentrantLock()
    private val lock = ReentrantLock()
    private var native = 0L
    private var width = 0
    private var height = 0

    @Volatile
    var apexEnabled = true
        set(value) {
            if (field == value) return
            field = value
            redrawFilter()
        }

    @Volatile
    var sharpness = 0.6f
        set(value) {
            if (!value.isFinite()) return
            val newValue = value.coerceIn(0f, 1f)
            if (field == newValue) return
            field = newValue
            redrawFilter()
        }

    /** The last successful frame actually used Apex, including the device capability check. */
    @Volatile
    var apexActive = false
        private set

    private fun redrawFilter() {
        if (game) handler.post {
            redrawAll = true
            requestFrame()
        }
    }

    @Volatile
    var background = if (game) 0xFF000000.toInt() else 0xFF1A1B26.toInt()
        set(value) {
            if (value == field) return
            field = value
            redrawAll = true
            requestFrame()
        }

    @Volatile
    var visibleHeight = 0

    private var presented = false

    @Volatile
    private var redrawAll = true
    private val dirty = IntArray(4)
    private val fills = IntArray(16)

    private var buffers = BufferDamage()
    private val callback = Choreographer.FrameCallback(::frame)

    private data class Scene(val layers: List<Layer>, val viewport: GameViewport?)
    @Volatile private var drawn = Scene(emptyList(), null)
    val scene get() = drawn.layers

    fun attach(
        surface: android.view.Surface,
        w: Int,
        h: Int,
        switching: Boolean = false,
    ): Boolean {
        if (!surface.isValid || w <= 0 || h <= 0) return false
        val ready = lifecycleLock.withLock {
            // Only retain the local window when moving to a different producer.
            // On resize a new Java Surface can still wrap the same buffer queue.
            // Disconnect EGL first on wl-render before configuring its buffers.
            if (!switching) {
                val old = lock.withLock { takeWindow() }
                releaseNative(old)
            }
            val next = try {
                Native.windowCreate(surface, w, h, translucent)
            } catch (_: RuntimeException) {
                0L // The remote owner may already have removed its Surface.
            }
            if (next == 0L) return@withLock false
            if (switching) {
                val old = lock.withLock { takeWindow() }
                releaseNative(old)
            }
            lock.withLock {
                native = next
                width = w
                height = h
                buffers = BufferDamage()
                redrawAll = true
            }
            true
        }
        if (!ready) {
            if (!switching) detach()
            return false
        }
        if (game) {
            if (surface !== target) hint(0)
            target = surface
            watchThermals()
            updateRate(newTarget = true)
        }
        requestFrame()
        return true
    }

    private fun takeWindow(): Long {
        val old = native
        native = 0L
        apexActive = false
        return old
    }

    private fun releaseNative(old: Long) {
        if (old == 0L) return
        if (Thread.currentThread() === thread) {
            Native.windowRelease(old)
            return
        }
        val done = CountDownLatch(1)
        val posted = handler.post {
            try {
                Native.windowRelease(old)
            } finally {
                done.countDown()
            }
        }
        if (posted) {
            var interrupted = false
            while (true) {
                try {
                    done.await()
                    break
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            if (interrupted) Thread.currentThread().interrupt()
        } else {
            Native.windowRelease(old)
        }
    }

    /** SurfaceHolder requires that no frame uses the surface once this returns. */
    fun detach() {
        hint(0)
        target = null
        listener?.let { callback ->
            listener = null
            runCatching { powerManager?.removeThermalStatusListener(callback) }
        }
        lifecycleLock.withLock {
            val old = lock.withLock { takeWindow() }
            releaseNative(old)
        }
    }

    fun release() {
        detach()
        thread.quitSafely()
    }

    @AnyThread
    fun requestFrame() {
        if (!frameRequested.compareAndSet(false, true)) return
        handler.post {
            val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
            c.postFrameCallback(callback)
        }
    }

    private fun frame(nanos: Long) {
        if (nanos - periodRead > 1_000_000_000L) {
            periodRead = nanos
            display()?.refreshRate?.takeIf { it >= 1f }?.let { vsyncPeriod = (1_000_000_000L / it).toLong() }
        }
        if (!pacer.draws(nanos, vsyncPeriod)) {
            choreographer?.postFrameCallback(callback)
            return
        }
        frameRequested.set(false)
        lock.withLock {
            if (native == 0L) return
            val next = synchronized(server) { buildScene() }
            redrawAll = collectDirty(next) && !draw(next)
            drawn = next
        }
        synchronized(server) {
            val time = (nanos / 1_000_000).toInt()
            for (l in scene) l.surface.flushFrames(time)
        }
    }

    private fun collectDirty(next: Scene): Boolean {
        val layers = next.layers
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = Int.MIN_VALUE
        var b = Int.MIN_VALUE
        for (layer in layers) {
            val store = layer.store ?: continue
            val d = synchronized(store) { store.takeDamage() } ?: continue
            val sx = layer.width.toFloat() / store.width
            val sy = layer.height.toFloat() / store.height
            l = minOf(l, layer.x + (d[0] * sx).toInt())
            t = minOf(t, layer.y + (d[1] * sy).toInt())
            r = maxOf(r, layer.x + kotlin.math.ceil(d[2] * sx).toInt())
            b = maxOf(b, layer.y + kotlin.math.ceil(d[3] * sy).toInt())
        }
        if (redrawAll || next != drawn) {
            l = 0
            t = 0
            r = width
            b = height
        }
        dirty[0] = l.coerceAtLeast(0)
        dirty[1] = t.coerceAtLeast(0)
        dirty[2] = r.coerceAtMost(width)
        dirty[3] = b.coerceAtMost(height)
        return dirty[0] < dirty[2] && dirty[1] < dirty[3]
    }

    private fun draw(next: Scene): Boolean {
        val layers = next.layers
        val gpu = next.viewport?.let { drawGame(layers, it) } == true
        if (!gpu) {
            apexActive = false
            if (!drawCpu(layers)) return false
        }
        if (!presented && layers.any { it.store != null }) {
            presented = true
            onFirstFrame()
        }
        return true
    }

    // Reconstruct the complete frame. A changed texel can affect pixels outside
    // the reported damage and EGL back buffers need not retain old contents.
    private fun drawGame(layers: List<Layer>, viewport: GameViewport): Boolean {
        if (!Native.gameBegin(native, viewport.x, viewport.y, viewport.width, viewport.height)) return false
        var used = false
        val enabled = apexEnabled
        val strength = sharpness
        val success: Boolean
        try {
            for (layer in layers) {
                val store = layer.store ?: continue
                synchronized(store) {
                    if (store.ptr == 0L) return@synchronized
                    val spatial = Native.gameBlit(
                        native, store.ptr, layer.x, layer.y, layer.width, layer.height,
                        enabled && !layer.inPopup, strength,
                    )
                    used = used || spatial
                }
            }
        } finally {
            success = Native.gameEnd(native)
        }
        apexActive = success && used
        return success
    }

    private fun drawCpu(layers: List<Layer>): Boolean {
        val buffer = Native.windowBegin(native)
        if (buffer == 0L) return false
        buffers.repaint(buffer, Native.windowCanary(native), dirty, width, height)
        // Also clear the letterbox behind a layer larger than its xdg geometry.
        var cleared = game
        if (game) Native.windowClear(native, dirty, fills, whole(dirty, fills), background)
        for (layer in layers) {
            val store = layer.store ?: continue
            synchronized(store) {
                val live = store.ptr != 0L
                if (!cleared) {
                    val covers = live && (store.opaque || Native.storeOpaque(store.ptr))
                    val n = if (covers) uncovered(dirty, layer.x, layer.y, layer.x + layer.width, layer.y + layer.height, fills) else whole(dirty, fills)
                    Native.windowClear(native, dirty, fills, n, background)
                    cleared = true
                }
                if (live) Native.windowBlit(native, store.ptr, layer.x, layer.y, layer.width, layer.height, store.opaque)
            }
        }
        if (!cleared) Native.windowClear(native, dirty, fills, whole(dirty, fills), background)
        buffers.drawn(buffer, Native.windowCanary(native))
        Native.windowEnd(native)
        return true
    }

    private fun buildScene(): Scene {
        val g = window.xdg.effectiveGeometry
        val output = server.output.scale
        val viewport = if (game) GameViewport.fit(g.width, g.height, width, visibleBottom()) else null
        val scale = viewport?.scale ?: (output * fitScale(g.width * output, g.height * output, width, visibleBottom()))
        val layers = ArrayList<Layer>()
        val x = (viewport?.x ?: 0) - g.x * scale
        val y = (viewport?.y ?: 0) - g.y * scale
        addTree(layers, window.surface, x, y, scale, inPopup = false)
        for (popup in server.popups) {
            if (server.toplevelOf(popup.surface) !== window) continue
            val origin = geometryOrigin(popup.xdg, scale, viewport) ?: continue
            val pg = popup.xdg.effectiveGeometry
            addTree(layers, popup.surface, origin.first - pg.x * scale, origin.second - pg.y * scale, scale, inPopup = true)
        }
        return Scene(layers, viewport)
    }

    private fun addTree(
        layers: MutableList<Layer>,
        surface: Surface,
        x: Float,
        y: Float,
        scale: Float,
        inPopup: Boolean,
    ) {
        for (sub in surface.children) if (sub.below) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
        val store = surface.store
        val w = ((store?.width ?: surface.bufferWidth) * scale / surface.bufferScale).roundToInt()
        val h = ((store?.height ?: surface.bufferHeight) * scale / surface.bufferScale).roundToInt()
        layers += Layer(surface, store, x.roundToInt(), y.roundToInt(), w, h, scale, inPopup)
        for (sub in surface.children) if (!sub.below) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
    }

    private fun geometryOrigin(
        xdg: XdgSurface,
        scale: Float,
        viewport: GameViewport?,
        depth: Int = 0,
    ): Pair<Float, Float>? {
        val left = viewport?.x?.toFloat() ?: 0f
        val top = viewport?.y?.toFloat() ?: 0f
        if (xdg.toplevel === window) return left to top
        val popup = xdg.popup ?: return null
        if (depth >= MAX_NESTING) return null
        val parent = geometryOrigin(popup.parent ?: return null, scale, viewport, depth + 1) ?: return null
        val p = popup.position
        val maxX = left + ((viewport?.width ?: width) - p.width * scale).coerceAtLeast(0f)
        val maxY = top + ((viewport?.height ?: visibleBottom()) - p.height * scale).coerceAtLeast(0f)
        val x = (parent.first + p.x * scale).coerceIn(left, maxX)
        val y = (parent.second + p.y * scale).coerceIn(top, maxY)
        return x to y
    }

    private fun visibleBottom() = visibleHeight.takeIf { it in 1..height } ?: height

    fun hitTest(
        x: Float,
        y: Float,
    ): SurfaceHit? {
        val frame = drawn
        if (frame.viewport?.contains(x, y) == false) return null
        val layers = frame.layers
        for (l in layers.asReversed()) {
            if (l.store == null || l.surface.destroyed || x < l.x || y < l.y || x >= l.x + l.width || y >= l.y + l.height) continue
            val lx = (x - l.x) / l.scale
            val ly = (y - l.y) / l.scale
            if (!l.surface.takesInput(lx, ly)) continue
            return SurfaceHit(l.surface, lx, ly, l.inPopup, l.scale)
        }
        val base = layers.firstOrNull { it.surface === window.surface } ?: return null
        return SurfaceHit(base.surface, (x - base.x) / base.scale, (y - base.y) / base.scale, scale = base.scale)
    }

    val hasPopups get() = scene.any { it.inPopup }

    private companion object {
        /** Linux apps draw in software under proot: following a 120 Hz screen took twice the CPU and battery. */
        const val LINUX_APP_FPS = 60
    }
}
