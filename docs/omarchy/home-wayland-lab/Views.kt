package android.view

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class Surface(val isValid: Boolean = true) {
    companion object {
        const val FRAME_RATE_COMPATIBILITY_DEFAULT = 0
        const val CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS = 0
    }

    var fps: Float? = null
        private set
    fun setFrameRate(rate: Float, compatibility: Int, strategy: Int) {
        check(isValid && compatibility == FRAME_RATE_COMPATIBILITY_DEFAULT && strategy == CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
        fps = rate
    }
}
class Display(val refreshRate: Float)
class Choreographer {
    fun interface FrameCallback { fun doFrame(time: Long) }
    fun postFrameCallback(cb: FrameCallback) {
        tick.schedule({ cb.doFrame(System.nanoTime()) }, 17, TimeUnit.MILLISECONDS)
    }
    companion object {
        private val tick = Executors.newSingleThreadScheduledExecutor { Thread(it).apply { isDaemon = true } }
        fun getInstance() = Choreographer()
    }
}
