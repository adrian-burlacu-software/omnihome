package com.phoshdroid.app

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One writer per opted-in Desktop or game task. Never reopen the input path. */
internal class SteamPad private constructor() {
    private val updates = Channel<SteamPadFrame>(Channel.CONFLATED)
    val input = SteamPadInput { updates.trySend(it) }
    @Volatile var ready = false
        private set
    @Volatile var steamAttached = false
        private set
    @Volatile private var sentInput = false

    @Volatile private var status = "Waiting for Steam pad"

    /** The two guest libraries report attachment independently. This does not
     * establish which mapping Steam selected or whether a game accepts it. */
    fun refresh(directory: File) {
        val dir = directory.toPath()
        fun attached(name: String) = runCatching {
            val marker = Files.readAttributes(dir.resolve(name), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            marker.isRegularFile && marker.size() == 0L
        }.getOrDefault(false)
        val valid = Files.isDirectory(dir, NOFOLLOW_LINKS)
        val steam = valid && attached("steam-pad-ready")
        val wine = valid && attached("steam-pad-wine")
        steamAttached = steam
        // These are milestones for this task, not proof the game handled a button.
        val steamRead = steam && attached("steam-pad-input")
        status = when {
            wine && attached("steam-pad-mapped") -> "Wine received Steam output"
            wine && attached("steam-pad-direct") ->
                if (steamRead) "Steam read input · Wine direct" else "Wine direct · Steam waiting"
            steamRead -> if (wine) "Steam read input · Wine idle" else "Steam read input · No Wine pad"
            sentInput && steam -> "Android sent input · Steam waiting"
            sentInput && !wine -> "Android sent input · No pad attached"
            steam && wine -> "Steam + Wine attached"
            steam -> "Steam pad attached"
            wine -> "Wine pad attached"
            else -> "Waiting for Steam pad"
        }
    }

    /** Called by bind on IO before guest startup. Publish a neutral pad synchronously,
     * then suspend until focused input changes. A slow filesystem cannot queue stale moves. */
    fun prepare(directory: File, scope: CoroutineScope) =
        scope.launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try {
                val dir = directory.toPath()
                if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return@launch
                FileChannel.open(dir.resolve("steam-pad"), CREATE_NEW, WRITE).use { file ->
                    val writer = Writer(file)
                    writer.publish(SteamPadFrame())
                    ready = true
                    try {
                        for (frame in updates) {
                            writer.publish(frame)
                            if (!sentInput && frame.engaged) sentInput = true
                        }
                    } finally {
                        writer.publish(SteamPadFrame(reset = true))
                    }
                }
            } catch (_: IOException) {
                // The controller menu shows that only the keyboard layout is available.
            } finally {
                ready = false
                updates.cancel()
            }
        }

    fun close() {
        input.release()
        updates.close()
    }

    private class Writer(private val file: FileChannel) {
        private val bytes = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        private var sequence = 0

        fun publish(frame: SteamPadFrame) {
            // The guest accepts only matching even counters. Mark the old record busy
            // before overwriting its data and commit the leading counter last.
            sequence += 2
            bytes.clear()
            bytes.putInt(0x3144504f).putInt(sequence - 1)
            bytes.putInt(frame.buttons)
            bytes.putShort(frame.lx.toShort()).putShort(frame.ly.toShort())
            bytes.putShort(frame.rx.toShort()).putShort(frame.ry.toShort())
            bytes.putShort(frame.lt.toShort()).putShort(frame.rt.toShort())
            bytes.putInt(if (frame.reset) 1 else 0).putInt(sequence)
            write(0, 8)
            write(8, 32)
            bytes.putInt(4, sequence)
            write(4, 8)
        }

        private fun write(start: Int, end: Int) {
            bytes.limit(end).position(start)
            while (bytes.hasRemaining()) {
                if (file.write(bytes, bytes.position().toLong()) <= 0) throw IOException("Short pad write")
            }
        }
    }

    companion object {
        fun forDesktop() = SteamPad()

        fun forLaunch(id: String, enabled: Boolean) =
            if (enabled && id != SteamWindow.POWDER && SteamWindow.appId(id) != null) SteamPad() else null

        fun label(id: String, enabled: Boolean, pad: SteamPad?, fallback: ControllerLayout): String = when {
            !enabled || id == SteamWindow.POWDER -> fallback.label
            pad == null -> "${fallback.label} · Relaunch for Steam Input"
            !pad.ready -> "${fallback.label} · Steam Input unavailable"
            else -> pad.status
        }
    }
}
