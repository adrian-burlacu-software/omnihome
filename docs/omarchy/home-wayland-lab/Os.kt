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
