package com.phoshdroid.app.input

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.termux.x11.input.TypeAsKeys
import java.io.File
import java.io.FileDescriptor

/**
 * Omnihome: the desktop's control input that the X path cannot carry, through the guest's helper
 * (omnihome-typer.py): Android's Back and Home, and the key bar's CTRL, ALT and SUPER shortcuts.
 * Between the X server and Hyprland (cage on wlroots' X11 backend, then Hyprland nested on cage)
 * modifiers are lost, so the helper presses shortcuts with a virtual keyboard of real keycodes
 * (omnihome-vkbd.py) and asks the desktop's shell to go back or home. On-screen text goes through
 * the IME bridge (ime/ImeBridge.kt) instead.
 *
 * The channel is a FIFO the helper creates under the shared /tmp: one line per item, in order,
 * `b` for Android's Back (the desktop's shell goes one step back), `h` for Android's Home (the
 * desktop goes home), `s <mods> <keysym>` and `c <mods> <base64>` for a shortcut. The helper also
 * still types `t <base64 utf-8>` text and `k <keysym name>` keys. Each line is written with a
 * single write of at most PIPE_BUF bytes, so lines never interleave. When there is no reader
 * (helper not running yet, desktop stopped) or the path is not a FIFO, the sink says so and
 * Termux:X11 falls back to its own path.
 */
class GuestTyping(
    private val fifo: File,
) : TypeAsKeys.Sink {
    private var fd: FileDescriptor? = null

    /** Android's Back: the helper asks the desktop's shell to go one step back (`b`). */
    @Synchronized
    override fun back(): Boolean = send("b\n")

    /**
     * A key bar shortcut (CTRL, ALT, SUPER on the bar): `s <mods> <keysym>` for a named key,
     * `c <mods> <base64>` for a character. The helper presses it with a virtual keyboard of real
     * keycodes (omnihome-vkbd.py), so Hyprland's bindings and apps' Ctrl shortcuts see it.
     */
    @Synchronized
    override fun shortcut(mods: String, key: String): Boolean {
        if (!mods.matches(MODS)) return false
        return when {
            key.codePointCount(0, key.length) == 1 ->
                send("c $mods ${java.util.Base64.getEncoder().encodeToString(key.toByteArray())}\n")
            key.matches(KEY_NAME) -> send("s $mods $key\n")
            else -> false
        }
    }

    /** Omnihome direct display: text from Android's keyboard, typed by the helper (`t` lines). */
    @Synchronized
    fun text(text: String): Boolean = pieces(text).all { send(lineForText(it)) }

    /** Omnihome direct display: one named key from Android's keyboard (`k <keysym>`). */
    @Synchronized
    fun key(name: String): Boolean = name.matches(KEY_NAME) && send("k $name\n")

    /** Android's Home: the helper takes the desktop home (an empty workspace, the home page; `h`). */
    @Synchronized
    fun home(): Boolean = send("h\n")

    @Synchronized
    fun close() {
        fd?.let { runCatching { Os.close(it) } }
        fd = null
    }

    private fun send(line: String): Boolean {
        val bytes = line.toByteArray()
        repeat(2) {
            val target = fd ?: open() ?: return false
            try {
                var off = 0
                while (off < bytes.size) off += Os.write(target, bytes, off, bytes.size - off)
                return true
            } catch (e: ErrnoException) {
                // EPIPE: the helper went away (a restart reopens it); EAGAIN: it is not reading.
                close()
            }
        }
        return false
    }

    private fun open(): FileDescriptor? {
        val path = fifo.path
        return try {
            if (!OsConstants.S_ISFIFO(Os.lstat(path).st_mode)) return null
            val opened =
                Os.open(path, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, 0)
            if (!OsConstants.S_ISFIFO(Os.fstat(opened).st_mode)) {
                Os.close(opened)
                return null
            }
            fd = opened
            opened
        } catch (e: ErrnoException) {
            // ENOENT: no helper yet; ENXIO: nobody reading.
            null
        }
    }

    companion object {
        private const val TAG = "OmnihomeTyping"
        private val KEY_NAME = Regex("^[A-Za-z0-9_]{1,32}$")
        private val MODS = Regex("^(ctrl|alt|shift|super)(\\+(ctrl|alt|shift|super)){0,3}$")
        private const val PIECE_BYTES = 1024

        /** Under the Termux prefix; the guest sees it as /tmp/omdroid-host/type.fifo. */
        const val FIFO = "tmp/omdroid-host/type.fifo"

        fun install(prefixDir: File): GuestTyping =
            GuestTyping(File(prefixDir, FIFO)).also {
                TypeAsKeys.sink = it
                Log.i(TAG, "Back, Home and key bar shortcuts go through the guest helper when it runs")
            }

        fun uninstall(typing: GuestTyping?) {
            if (TypeAsKeys.sink === typing) TypeAsKeys.sink = null
            typing?.close()
        }

        /** A `t` line; the helper still types these (its tests use them). */
        fun lineForText(text: String): String = "t " + java.util.Base64.getEncoder().encodeToString(text.toByteArray()) + "\n"

        /**
         * Splits at code point boundaries into pieces of at most [PIECE_BYTES] bytes of UTF-8, so
         * every `t` line stays under PIPE_BUF (4 KiB) after base64.
         */
        fun pieces(text: String): List<String> {
            val out = ArrayList<String>()
            val piece = StringBuilder()
            var size = 0
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val n = Character.charCount(cp)
                val len = String(Character.toChars(cp)).toByteArray().size
                if (size + len > PIECE_BYTES && piece.isNotEmpty()) {
                    out += piece.toString()
                    piece.setLength(0)
                    size = 0
                }
                piece.appendCodePoint(cp)
                size += len
                i += n
            }
            if (piece.isNotEmpty()) out += piece.toString()
            return out
        }
    }
}
