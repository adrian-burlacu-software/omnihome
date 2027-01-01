package android.os

import java.util.concurrent.Executors

object SystemClock {
    fun uptimeMillis() = System.nanoTime() / 1_000_000L
    fun sleep(ms: Long) = Thread.sleep(ms)
}

class Looper {
    companion object { fun getMainLooper() = Looper() }
    val queue = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
}
class Handler(private val looper: Looper) {
    fun post(task: Runnable) = looper.queue.execute(task)
}
class HandlerThread(private val name: String) {
    val looper = Looper()
    fun start() = Unit
    fun quitSafely() = Unit
}

class PowerManager {
    companion object {
        const val THERMAL_STATUS_NONE = 0
        const val THERMAL_STATUS_LIGHT = 1
        const val THERMAL_STATUS_MODERATE = 2
        const val THERMAL_STATUS_SEVERE = 3
    }
    interface OnThermalStatusChangedListener {
        fun onThermalStatusChanged(status: Int)
    }
    var listener: OnThermalStatusChangedListener? = null
        private set
    fun addThermalStatusListener(next: OnThermalStatusChangedListener) {
        check(listener == null)
        listener = next
    }
    fun removeThermalStatusListener(previous: OnThermalStatusChangedListener) {
        check(listener === previous)
        listener = null
    }
}
