package android.view

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class Surface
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
