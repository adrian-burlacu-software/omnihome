package com.phoshdroid.app.input

import com.termux.x11.input.TypeAsKeys
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** The host's line format against the real guest helper, with a fake wtype that records. */
class GuestTypingTest {
    @TempDir
    lateinit var dir: File

    private val helper: File =
        generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "rootfs/overlay/etc/phoshdroid/complete/omnihome-typer.py") }
            .first { it.isFile }

    private fun typed(vararg lines: String): List<String> = typedWith(null, *lines)

    private fun typedWith(vkbd: String?, vararg lines: String): List<String> {
        val log = File(dir, "wtype.log")
        val vkbdFile = vkbd?.let { File(dir, "vkbd.py").apply { writeText(it.replace("%r", "'" + log.path + "'")) } }
        val fake =
            File(dir, "wtype").apply {
                writeText(
                    "#!/bin/bash\n" +
                        "if [ \"\$1\" = - ]; then printf 'text:%s|%s\\n' \"\$WAYLAND_DISPLAY\" \"\$(cat)\" >> '${log.path}'\n" +
                        "else printf 'keys:%s|%s\\n' \"\$WAYLAND_DISPLAY\" \"\$*\" >> '${log.path}'; fi\n",
                )
                setExecutable(true)
            }
        // hyprctl and qs, for Home and Back: record the call.
        for (name in listOf("hyprctl", "qs"))
            File(dir, name).apply {
                writeText("#!/bin/bash\nprintf '$name:%s\\n' \"\$*\" >> '${log.path}'\n")
                setExecutable(true)
            }
        val fifo = File(dir, "host/type.fifo")
        val process =
            ProcessBuilder("python3", "-I", helper.path)
                .redirectErrorStream(true)
                .also {
                    it.environment()["OMNIHOME_TYPE_FIFO"] = fifo.path
                    it.environment()["XDG_RUNTIME_DIR"] = dir.path
                    it.environment()["OMNIHOME_WTYPE"] = fake.path
                    it.environment()["OMNIHOME_TYPE_DISPLAY"] = "wayland-1"
                    it.environment()["HYPRLAND_INSTANCE_SIGNATURE"] = "test"
                    it.environment()["OMNIHOME_SHELL_DIR"] = "/shell"
                    vkbdFile?.let { f -> it.environment()["OMNIHOME_VKBD"] = f.path }
                    it.environment()["PATH"] = dir.path + ":" + System.getenv("PATH")
                }.start()
        try {
            val deadline = System.currentTimeMillis() + 10_000
            while (!fifo.exists() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            FileOutputStream(fifo).use { out -> lines.forEach { out.write(it.toByteArray()); out.flush(); Thread.sleep(30) } }
            val expected = lines.size
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(100)
                if (log.isFile && log.readLines().size >= 1 && System.currentTimeMillis() > deadline - 8_000) break
            }
            Thread.sleep(300)
            return if (log.isFile) log.readLines() else emptyList()
        } finally {
            process.destroy()
            process.waitFor(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `shifted characters, accents and emoji reach wtype exactly`() {
        val out = typed(GuestTyping.lineForText("aA_-\$"), GuestTyping.lineForText("é😀 Ünï"))
        assertEquals("aA_-\$é😀 Ünï", out.filter { it.startsWith("text:") }.joinToString("") { it.substringAfter('|') })
        assertTrue(out.all { it.contains("wayland-1|") })
    }

    @Test
    fun `keys stay in order with text`() {
        val out =
            typed(
                GuestTyping.lineForText("ls"),
                "k Return\n",
                GuestTyping.lineForText("cd x"),
                "k BackSpace\n",
                GuestTyping.lineForText("a\nb"),
            )
        assertEquals(
            listOf("text:wayland-1|ls", "keys:wayland-1|-k Return", "text:wayland-1|cd x", "keys:wayland-1|-k BackSpace", "text:wayland-1|a", "keys:wayland-1|-k Return", "text:wayland-1|b"),
            out,
        )
    }

    @Test
    fun `Home takes the desktop home, in order with typing`() {
        val out = typed(GuestTyping.lineForText("a"), "h\n", GuestTyping.lineForText("b"))
        assertEquals(
            listOf(
                "text:wayland-1|a",
                "hyprctl:dispatch hl.dsp.focus({ workspace = \"empty\" })",
                "qs:ipc -p /shell call shell call omamobile.home goHome ",
                "text:wayland-1|b",
            ),
            out,
        )
    }

    @Test
    fun `key bar shortcuts reach the virtual keyboard`() {
        // A fake omnihome-vkbd.py that records each press.
        val out =
            typedWith(
                vkbd = "def press(combo, display=None):\n    open(%r, 'a').write('vkbd:' + combo + '\\n')\n",
                "s super Return\n",
                "c ctrl+shift ${java.util.Base64.getEncoder().encodeToString("c".toByteArray())}\n",
                "c super ${java.util.Base64.getEncoder().encodeToString(" ".toByteArray())}\n",
                "s hyper x\n",
                "c super ${java.util.Base64.getEncoder().encodeToString("ab".toByteArray())}\n",
            )
        assertEquals(listOf("vkbd:super+Return", "vkbd:ctrl+shift+c", "vkbd:super+ "), out)
    }

    @Test
    fun `malformed lines and odd key names are ignored`() {
        val out = typed("k -M\n", "x whatever\n", "t !!!notbase64\n", "k Return;rm\n", GuestTyping.lineForText("ok"))
        assertEquals(listOf("text:wayland-1|ok"), out)
    }

    @Test
    fun `long text is split at code points under the pipe limit`() {
        val text = "é".repeat(700) + "😀".repeat(300)
        val pieces = GuestTyping.pieces(text)
        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.all { it.toByteArray().size <= 1024 })
        assertTrue(pieces.all { GuestTyping.lineForText(it).length < 4096 })
    }

    @Test
    fun `on-screen keys the sink carries`() {
        assertEquals("BackSpace", TypeAsKeys.keysymName(android.view.KeyEvent.KEYCODE_DEL))
        assertEquals("Return", TypeAsKeys.keysymName(android.view.KeyEvent.KEYCODE_ENTER))
        assertNull(TypeAsKeys.keysymName(android.view.KeyEvent.KEYCODE_A))
    }
}
