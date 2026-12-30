package com.phoshdroid.app

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SteamArtworkTest {
    private val hash = "ab".repeat(20)
    private fun cache(root: Path) =
        Files.createDirectories(root.resolve("home/omarchy/.local/share/Steam/appcache/librarycache"))

    private fun lookup(root: Path, id: String = "42") =
        SteamArtwork.read(root, id) { _, read -> read().decodeToString().takeUnless { it == "corrupt" } }

    @Test fun `portrait wins over headers across flat direct and hashed layouts`(@TempDir root: Path) {
        val cache = cache(root)
        Files.writeString(cache.resolve("42_header.jpg"), "flat header")
        assertEquals("flat header", lookup(root))
        val game = Files.createDirectory(cache.resolve("42"))
        Files.writeString(game.resolve("library_header.jpg"), "header")
        Files.writeString(cache.resolve("42_library_600x900.jpg"), "flat portrait")
        assertEquals("flat portrait", lookup(root))
        val folder = Files.createDirectory(game.resolve(hash))
        val cover = Files.writeString(folder.resolve("library_600x900.jpg"), "modern portrait")
        assertEquals("modern portrait", lookup(root))
        Files.writeString(cover, "corrupt")
        assertEquals("flat portrait", lookup(root))
        Files.delete(cache.resolve("42_library_600x900.jpg"))
        assertEquals("header", lookup(root))
    }

    @Test fun `canonical ids and known artwork paths only`(@TempDir root: Path) {
        val cache = cache(root)
        Files.writeString(cache.resolve("4294967295_library_capsule.png"), "maximum")
        assertEquals("maximum", lookup(root, "4294967295"))
        for (bad in listOf("0", "042", "４２", "42\n", "4294967296", "../42", "42/1")) {
            assertNull(lookup(root, bad))
        }
        val game = Files.createDirectory(cache.resolve("42"))
        Files.writeString(game.resolve("logo.png"), "logo")
        Files.writeString(Files.createDirectory(game.resolve("other")).resolve("header.jpg"), "other")
        Files.writeString(Files.createDirectories(game.resolve("$hash/$hash")).resolve("header.jpg"), "nested")
        assertNull(lookup(root))
    }

    @Test fun `reject redirected guest directories and files`(@TempDir dir: Path) {
        val root = dir.resolve("guest")
        val cache = cache(root)
        val outside = Files.createDirectory(dir.resolve("other"))
        val header = Files.writeString(outside.resolve("header.jpg"), "outside")
        Files.createSymbolicLink(cache.resolve("42_header.jpg"), header)
        val game = Files.createSymbolicLink(cache.resolve("42"), outside)
        assertNull(lookup(root))
        Files.delete(game)
        Files.createSymbolicLink(Files.createDirectory(game).resolve(hash), outside)
        assertNull(lookup(root))
        Files.writeString(game.resolve("header.jpg"), "inside")
        assertEquals("inside", lookup(root))
        assertNull(lookup(Files.createSymbolicLink(dir.resolve("alias"), root)))
        val appcache = cache.parent
        val moved = Files.move(appcache, dir.resolve("moved"))
        Files.createSymbolicLink(appcache, moved)
        assertNull(lookup(root))
    }

    @Test fun `bound encoded bytes decoder attempts and bitmap dimensions`(@TempDir root: Path) {
        val cache = cache(root)
        Files.write(cache.resolve("42_header.jpg"), ByteArray(1_048_577))
        Files.createFile(cache.resolve("42_library_600x900.jpg"))
        assertNull(lookup(root))
        repeat(6) { n ->
            val folder = Files.createDirectories(cache.resolve("42/" + n.toString().padStart(40, '0')))
            Files.writeString(folder.resolve("library_600x900.jpg"), "unreadable")
        }
        var count = 0
        assertNull(SteamArtwork.read<String>(root, "42") { _, _ -> count++; null })
        assertEquals(4, count)
        assertEquals(1, SteamArtwork.sample(180, 270))
        assertEquals(2, SteamArtwork.sample(460, 215))
        assertEquals(4, SteamArtwork.sample(600, 900))
        assertNull(SteamArtwork.sample(0, 100))
        assertNull(SteamArtwork.sample(2049, 30))
    }

    @Test fun `replacing the same cover invalidates its bitmap cache key`(@TempDir root: Path) {
        val cover = Files.writeString(cache(root).resolve("42_header.jpg"), "one")
        fun stamp() = SteamArtwork.read(root, "42") { key, _ -> key }
        val original = stamp()
        assertNotNull(original)
        assertEquals(original, stamp())
        Files.writeString(cover, "replacement")
        assertNotEquals(original, stamp())
    }
}
