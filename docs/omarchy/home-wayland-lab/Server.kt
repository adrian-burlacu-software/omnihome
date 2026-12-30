import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.WindowManagerHooks
import dev.omalauncher.wayland.WindowRenderer
import dev.omalauncher.wayland.XdgToplevel
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

fun main(args: Array<String>) {
    val socket = File(args[0])
    require(socket.isAbsolute && !socket.exists())
    val frame = CountDownLatch(1)
    val gone = CountDownLatch(1)
    val windows = mutableSetOf<XdgToplevel>()
    val manager = object : WindowManagerHooks {
        override fun toplevelCreated(toplevel: XdgToplevel) {
            val server = toplevel.client.server
            val output = server.output
            println("WINDOW ${toplevel.appId} ${toplevel.title}")
            windows += toplevel
            val renderer = WindowRenderer(server, toplevel, onFirstFrame = {
                println("FRAME ${toplevel.appId} ${toplevel.title}")
                frame.countDown()
            })
            toplevel.renderer = renderer
            renderer.attach(android.view.Surface(), output.widthPx, output.heightPx)
            toplevel.configure(output.widthPx / output.scale, output.heightPx / output.scale, true)
            server.input.setKeyboardFocus(toplevel.surface) {
                val field = server.input.textField(toplevel.surface)
                println("TEXT focus=${field != null} terminal=${field?.terminal == true}")
            }
        }
        override fun toplevelDestroyed(toplevel: XdgToplevel) {
            windows -= toplevel
            if (windows.isEmpty()) gone.countDown()
        }
    }
    val server = WaylandServer(socket.path, manager)
    server.updateOutput(OutputInfo(1280, 720, 1, 245, 140))
    server.input.setKeymap(File(checkNotNull(System.getProperty("java.library.path"))))
    server.use {
        it.start()
        println("READY")
        check(frame.await(40, TimeUnit.SECONDS)) { "No frame" }
        Thread.sleep(500)
        val current = synchronized(server) { windows.lastOrNull() }
        when (System.getenv("WL_EXERCISE")) {
            "calculator" -> checkNotNull(current).exerciseCalculator()
            "exit", "nvim" -> {
                check(current?.appId == "foot")
                val command = if (System.getenv("WL_EXERCISE") == "nvim") ":qa!\n" else "exit 0\n"
                server.postInput { type(command) }
                check(gone.await(5, TimeUnit.SECONDS)) { "Foot did not exit normally" }
            }
            "keyboard" -> server.postInput { type("Omdroid: Áβ!?\n") }
        }
        Thread.sleep(500)
        synchronized(server) { windows.forEach { w -> w.close() } }
        gone.await(2, TimeUnit.SECONDS)
        for (attempt in 1..12) {
            if (synchronized(server) { server.clients.isEmpty() }) break
            Thread.sleep(100)
        }
    }
    socket.delete()
}


private fun XdgToplevel.exerciseCalculator() {
    check(appId == "omacalc")
    val output = checkNotNull(renderer)
    val server = client.server
    // 7 × 6 = 42 via the actual hit test, touch and frame code paths.
    for ((x, y) in listOf(173 to 373, 1107 to 373, 796 to 467, 1107 to 655)) {
        val hit = checkNotNull(output.hitTest(x.toFloat(), y.toFloat()))
        server.postInput { touchDown(hit.surface, 0, hit.x, hit.y) }
        Thread.sleep(80)
        server.postInput { touchUp(0) }
        Thread.sleep(160)
    }
    Thread.sleep(400)
    System.getenv("WL_SNAPSHOT")?.let { path -> File(path).copyTo(File("$path.touch.ppm"), overwrite = true) }
    output.attach(android.view.Surface(), 960, 640)
    synchronized(server) {
        server.updateOutput(OutputInfo(960, 640, 1, 180, 120))
        configure(960, 640, true)
    }
    Thread.sleep(500)
    server.postInput { type("+1\n") }
    Thread.sleep(500)
}
