package com.phoshdroid.app.launch

import com.github.luben.zstd.ZstdOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/** Builds signed releases and bundles the way `rootfs/pack-overlay.sh` does, with throwaway keys. */
object OverlayOtaFixtures {
    sealed interface Member {
        val name: String
    }

    class FileMember(override val name: String, val bytes: ByteArray) : Member
    class DirMember(override val name: String) : Member
    class SymlinkMember(override val name: String, val target: String) : Member

    fun keyPair(curve: String = "secp256r1"): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec(curve)) }.generateKeyPair()

    fun pem(key: PublicKey): String =
        "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.encoded) +
            "\n-----END PUBLIC KEY-----\n"

    fun sign(data: ByteArray, key: PrivateKey): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(data)
            sign()
        }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** `guest-overlay.manifest` plus `guest-overlay/<path>` for every file, in the packer's sorted order. */
    fun overlayMembers(files: Map<String, String>): List<Member> {
        val sorted = files.toSortedMap()
        val manifest = buildString {
            append("omdroid-overlay-v1\n")
            for ((path, text) in sorted) {
                val bytes = text.toByteArray()
                append("${sha256(bytes)}\t${bytes.size}\t$path\n")
            }
        }
        return listOf<Member>(FileMember("guest-overlay.manifest", manifest.toByteArray())) +
            sorted.map { (path, text) -> FileMember("guest-overlay/$path", text.toByteArray()) }
    }

    fun tarZst(members: List<Member>): ByteArray {
        val tar = ByteArrayOutputStream()
        TarArchiveOutputStream(tar).use { out ->
            out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for (member in members) {
                // preserveAbsolutePath: the constructor would otherwise strip the leading slash a test needs.
                when (member) {
                    is FileMember -> {
                        val entry = TarArchiveEntry(member.name, true).apply { size = member.bytes.size.toLong(); mode = 420 }
                        out.putArchiveEntry(entry)
                        out.write(member.bytes)
                        out.closeArchiveEntry()
                    }
                    is DirMember -> {
                        out.putArchiveEntry(TarArchiveEntry(member.name.trimEnd('/') + "/", true))
                        out.closeArchiveEntry()
                    }
                    is SymlinkMember -> {
                        val entry = TarArchiveEntry(member.name, TarArchiveEntry.LF_SYMLINK, true).apply { linkName = member.target }
                        out.putArchiveEntry(entry)
                        out.closeArchiveEntry()
                    }
                }
            }
        }
        val compressed = ByteArrayOutputStream()
        ZstdOutputStream(compressed).use { it.write(tar.toByteArray()) }
        return compressed.toByteArray()
    }

    fun releaseJson(
        bundle: ByteArray,
        versionName: String = "0.1.17",
        versionCode: Int = 108,
        minApp: Int = 100,
        generation: Int = 5,
    ): ByteArray =
        ("{\"schema\":\"omdroid-overlay-release-v2\",\"versionName\":\"$versionName\",\"versionCode\":$versionCode," +
            "\"generation\":$generation,\"minAppVersionCode\":$minApp," +
            "\"bundle\":\"overlay-$versionName-$versionCode.tar.zst\"," +
            "\"sha256\":\"${sha256(bundle)}\",\"size\":${bundle.size}}\n").toByteArray()
}
