import android.os.PowerManager
import android.view.Surface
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
    val game = System.getenv("WL_EXERCISE") == "game"
    val width = if (game) System.getenv("OMARCHY_OUTPUT_WIDTH")?.toInt() ?: 1280 else 1280
    val height = if (game) System.getenv("OMARCHY_OUTPUT_HEIGHT")?.toInt() ?: 720 else 720
    val refresh = if (game) System.getenv("OMARCHY_REFRESH_MHZ")?.toInt() ?: 60_000 else 60_000
    val power = PowerManager()
    val local = Surface()
    val frame = CountDownLatch(1)
    val gone = CountDownLatch(1)
    val windows = mutableSetOf<XdgToplevel>()
    val manager = object : WindowManagerHooks {
        override fun toplevelCreated(toplevel: XdgToplevel) {
            val server = toplevel.client.server
            val output = server.output
            println("WINDOW ${toplevel.appId} ${toplevel.title}")
            windows += toplevel
            val renderer = WindowRenderer(server, toplevel, game = game, powerManager = power, onFirstFrame = {
                println("FRAME ${toplevel.appId} ${toplevel.title}")
                frame.countDown()
            })
            toplevel.renderer = renderer
            if (game) {
                renderer.gameFps = output.refreshMhz / 1000
                check(renderer.attach(local, 1600, 1068))
            } else check(renderer.attach(Surface(), output.widthPx, output.heightPx))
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
    val server = WaylandServer(socket.path, manager, gameWindow = game)
    server.updateOutput(OutputInfo(width, height, 1, 245, 140, refresh))
    server.input.setKeymap(File(checkNotNull(System.getProperty("java.library.path"))))
    server.use {
        it.start()
        println("READY")
        check(frame.await(40, TimeUnit.SECONDS)) { "No frame" }
        Thread.sleep(500)
        val current = synchronized(server) { windows.lastOrNull() }
        when (System.getenv("WL_EXERCISE")) {
            "game" -> {
                val renderer = checkNotNull(current?.renderer)
                val hit = checkNotNull(renderer.hitTest(800f, 534f))
                check(hit.x == width / 2f && hit.y == height / 2f)
                check(renderer.hitTest(800f, 80f) == null && renderer.hitTest(800f, 990f) == null)
                println("GAME coordinates and letterbox OK")
                val fps = refresh / 1000f
                check(local.fps == fps)
                val listener = checkNotNull(power.listener)
                listener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_SEVERE)
                check(local.fps == 30f)
                listener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_MODERATE)
                check(local.fps == 30f)
                listener.onThermalStatusChanged(PowerManager.THERMAL_STATUS_LIGHT)
                check(local.fps == fps)
                val remote = Surface()
                check(!renderer.attach(Surface(false), 1600, 1068, switching = true))
                check(local.fps == fps)
                check(renderer.attach(remote, 1600, 1068, switching = true))
                check(local.fps == 0f && remote.fps == fps)
                println("GAME ${width}x${height} at $fps Hz · switch, thermal throttle and recovery OK")
                // A nested compositor maps its output before the inner app starts.
                val ready = File(socket.parentFile, "ready")
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(24)
                while (!ready.isFile && System.nanoTime() < deadline) Thread.sleep(100)
                check(ready.isFile) { "No nested game client" }
                Thread.sleep(500)
                val start = checkNotNull(renderer.hitTest(550f, 534f))
                server.postInput {
                    pointerMotion(start.surface, start.x, start.y)
                    pointerButton(dev.omalauncher.wayland.BTN_LEFT, true)
                }
                for (offset in 1..10) {
                    val drag = checkNotNull(renderer.hitTest(550f + offset * 15f, 534f))
                    server.postInput { pointerMotion(drag.surface, drag.x, drag.y) }
                    Thread.sleep(40)
                }
                server.postInput { pointerButton(dev.omalauncher.wayland.BTN_LEFT, false) }
                Thread.sleep(250)
                server.postInput { type("game-input\n") }
                val typed = File(socket.parentFile, "typed")
                while (!typed.isFile && System.nanoTime() < deadline) Thread.sleep(100)
                check(typed.isFile) { "Game input timed out" }
                Thread.sleep(700)
                renderer.release()
                check(remote.fps == 0f && power.listener == null)
                println("GAME surface and thermal listener released")
            }
            "calculator" -> checkNotNull(current).exerciseCalculator()
            "exit", "nvim" -> {
                check(current?.appId == "foot")
                val command = if (System.getenv("WL_EXERCISE") == "nvim") ":qa!\n" else "exit 0\n"
                server.postInput { type(command) }
                check(gone.await(5, TimeUnit.SECONDS)) { "Foot did not exit normally" }
            }
            "keyboard" -> {
                check(power.listener == null)
                server.postInput { type("Omdroid: Áβ!?\n") }
            }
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
    output.attach(Surface(), 960, 640)
    synchronized(server) {
        server.updateOutput(OutputInfo(960, 640, 1, 180, 120))
        configure(960, 640, true)
    }
    Thread.sleep(500)
    server.postInput { type("+1\n") }
    Thread.sleep(500)
}
