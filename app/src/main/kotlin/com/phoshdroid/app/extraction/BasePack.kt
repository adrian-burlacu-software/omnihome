package com.phoshdroid.app.extraction

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * Omnihome: the desktop's large files that never change between our releases.
 *
 * rootfs.bin, bootstrap.bin, desktop.bin and guest-update.bin come unchanged from the Omdroid
 * release this line is built on, and were 93% of every APK (1.16 of 1.25 GB). They now live in
 * one GitHub release of their own (rootfs/base-pack.properties), and the app downloads each one the
 * first time something needs it: a fresh install, a factory reset, a move to a new base. An
 * update of the app alone needs none of them.
 *
 * A file the APK still carries (a developer build, the TensorFold APK) is read from the APK.
 * Otherwise it is downloaded to [dir] as `<name>.part`, resumed after an interruption, checked
 * against its pinned size and SHA-256, and only then renamed to `<name>`; `<name>.ok` records
 * the digest it passed with, so later starts trust it without hashing a gigabyte again.
 */
class BasePack(
    private val dir: File,
    val manifest: Manifest,
    private val inApk: (String) -> Boolean,
    private val openFromApk: (String) -> InputStream,
    private val fetch: Fetch,
    private val freeBytes: () -> Long = { dir.usableSpace },
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    data class Entry(val name: String, val bytes: Long, val sha256: String, val url: String)

    data class Manifest(val tag: String, val files: Map<String, Entry>) {
        companion object {
            /**
             * `format=1`, `repository=owner/name`, `tag=...`, `files=a,b,...`, then for each file
             * `<name>.bytes=` and `<name>.sha256=`. The files are assets of that GitHub release.
             */
            fun parse(input: InputStream): Manifest {
                val p = java.util.Properties().apply { load(input) }
                require(p.getProperty("format") == "1") { "unknown base pack format" }
                val repo = requireNotNull(p.getProperty("repository")) { "no repository" }
                val tag = requireNotNull(p.getProperty("tag")) { "no tag" }
                require(Regex("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+").matches(repo) && Regex("[A-Za-z0-9._-]+").matches(tag)) {
                    "bad repository or tag"
                }
                val entries = LinkedHashMap<String, Entry>()
                for (name in p.getProperty("files", "").split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                    require(Regex("[A-Za-z0-9._-]+").matches(name)) { "bad base pack file name $name" }
                    val sha = p.getProperty("$name.sha256", "").lowercase()
                    require(Regex("[0-9a-f]{64}").matches(sha)) { "bad sha256 for $name" }
                    val bytes = p.getProperty("$name.bytes")?.toLongOrNull() ?: 0L
                    require(bytes > 0) { "bad size for $name" }
                    entries[name] = Entry(name, bytes, sha, "https://github.com/$repo/releases/download/$tag/$name")
                }
                return Manifest(tag, entries)
            }
        }
    }

    /** One HTTP GET from [offset]: the status code and the body. */
    fun interface Fetch {
        fun get(url: String, offset: Long): Response
    }

    class Response(val code: Int, val body: InputStream, val close: () -> Unit = { body.close() })

    data class Progress(val name: String, val done: Long, val total: Long)

    class DownloadException(message: String, cause: Throwable? = null) : IOException(message, cause)

    /** Whether [name] can be opened without a download. */
    fun available(name: String): Boolean = inApk(name) || verified(name)

    /** Bytes still to download for [names] (those that are neither in the APK nor kept). */
    fun missingBytes(names: Collection<String>): Long =
        names.filterNot(::available).sumOf { manifest.files[it]?.bytes ?: 0L }

    /** Opens [name], downloading it first if needed; [progress] hears about the download. */
    fun open(name: String, progress: (Progress) -> Unit = {}): InputStream {
        if (inApk(name)) return openFromApk(name)
        ensure(name, progress)
        return FileInputStream(File(dir, name))
    }

    private fun verified(name: String): Boolean {
        val entry = manifest.files[name] ?: return false
        val file = File(dir, name)
        val ok = File(dir, "$name.ok")
        return file.isFile && file.length() == entry.bytes && ok.isFile && ok.readText().trim() == entry.sha256
    }

    /** Downloads [name] unless it is already kept. One download per file at a time. */
    fun ensure(name: String, progress: (Progress) -> Unit = {}) {
        val entry = manifest.files[name] ?: throw DownloadException("$name is not part of base pack ${manifest.tag}")
        synchronized(lockFor(name)) {
            if (verified(name)) return
            check(dir.isDirectory || dir.mkdirs()) { "Cannot create ${dir.path}" }
            val part = File(dir, "$name.part")
            File(dir, name).delete()
            File(dir, "$name.ok").delete()
            if (part.length() > entry.bytes) part.delete()
            val needed = entry.bytes - part.length()
            if (freeBytes() < needed + RESERVE_BYTES) {
                throw DownloadException("Not enough free space to download $name (${needed / MB} MB)")
            }
            var failures = 0
            while (part.length() < entry.bytes) {
                try {
                    download(entry, part, progress)
                    failures = 0
                } catch (e: IOException) {
                    if (e is DownloadException || ++failures > RETRIES) {
                        throw e as? DownloadException ?: DownloadException("Could not download $name: ${e.message}", e)
                    }
                    sleep(1000L shl (failures - 1).coerceAtMost(4))
                }
            }
            val digest = sha256(part)
            if (digest != entry.sha256) {
                part.delete()
                throw DownloadException("$name did not match its checksum after download; it was discarded, try again")
            }
            File(dir, "$name.ok").writeText(digest + "\n")
            check(part.renameTo(File(dir, name))) { "Cannot keep $name" }
        }
    }

    private fun download(entry: Entry, part: File, progress: (Progress) -> Unit) {
        val offset = part.length()
        val response = fetch.get(entry.url, offset)
        try {
            val append = when (response.code) {
                206 -> true
                200 -> false // the server ignored the range: start over
                416 -> { part.delete(); return } // the part is wrong; start over
                else -> throw IOException("HTTP ${response.code} for ${entry.name}")
            }
            var done = if (append) offset else 0L
            FileOutputStream(part, append).use { out ->
                val buffer = ByteArray(256 * 1024)
                var lastReport = 0L
                while (true) {
                    val n = response.body.read(buffer)
                    if (n < 0) break
                    if (done + n > entry.bytes) throw DownloadException("${entry.name} is larger than expected")
                    out.write(buffer, 0, n)
                    done += n
                    if (done - lastReport >= REPORT_BYTES || done == entry.bytes) {
                        lastReport = done
                        progress(Progress(entry.name, done, entry.bytes))
                    }
                }
                out.fd.sync()
            }
            if (done < entry.bytes) throw IOException("connection ended at ${done / MB} of ${entry.bytes / MB} MB")
        } finally {
            response.close()
        }
    }

    companion object {
        const val MANIFEST_ASSET = "base-pack.properties"
        private const val MB = 1024L * 1024
        private const val RESERVE_BYTES = 256 * MB
        private const val REPORT_BYTES = 4 * MB
        private const val RETRIES = 5
        private val locks = HashMap<String, Any>()

        private fun lockFor(name: String): Any = synchronized(locks) { locks.getOrPut(name) { Any() } }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
