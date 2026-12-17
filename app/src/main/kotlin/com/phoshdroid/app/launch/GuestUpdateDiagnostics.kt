package com.phoshdroid.app.launch

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * Formats actionable, copyable diagnostics for a failed staged guest migration.
 *
 * Reads the migration exception and, when a candidate transaction directory was
 * created, the relevant tail of its `transaction.log` — never the unrelated
 * desktop `omarchy-session.log` from an earlier session.
 */
object GuestUpdateDiagnostics {
    private const val DEFAULT_TAIL_LINES = 20
    private const val MAX_LINE_CHARS = 300

    fun format(
        headline: String,
        transactionsDir: File,
        candidateName: String? = null,
        error: Throwable? = null,
        maxLogLines: Int = DEFAULT_TAIL_LINES,
    ): String {
        val parts = mutableListOf(headline)
        error?.let { formatError(it) }
            ?.takeIf { it.isNotBlank() }
            ?.let { parts += it }
        readTransactionTail(transactionsDir, candidateName, maxLogLines)
            .takeIf { it.isNotBlank() }
            ?.let { parts += it }
        return parts.joinToString("\n\n")
    }

    private fun formatError(error: Throwable): String {
        var root: Throwable = error
        var depth = 0
        while (root.cause != null && root.cause !== root && depth < 16) {
            root = root.cause!!
            depth++
        }
        val name = root.javaClass.simpleName.ifBlank { root.javaClass.name }
        val message = root.message?.trim().orEmpty()
        return if (message.isEmpty()) name else "$name: ${truncate(message)}"
    }

    private fun readTransactionTail(
        transactionsDir: File,
        candidateName: String?,
        maxLines: Int,
    ): String {
        if (candidateName.isNullOrBlank() || maxLines <= 0) return ""
        if (candidateName.contains('/') || candidateName.contains('\\') || candidateName == "." || candidateName == "..") {
            return ""
        }
        val log = File(File(transactionsDir, candidateName), "transaction.log")
        return try {
            val path = log.toPath()
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                ""
            } else {
                // Keep the pacman/migration lines immediately preceding any Python
                // traceback (whose CalledProcessError line can dump 655 package names).
                val beforeTraceback = ArrayDeque<String>()
                val rawTail = ArrayDeque<String>()
                var sawTraceback = false
                log.bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        val line = raw.trimEnd()
                        if (line.isBlank()) return@forEach
                        val formatted = truncate(line)
                        if (rawTail.size == maxLines) rawTail.removeFirst()
                        rawTail.addLast(formatted)
                        if (!sawTraceback) {
                            if (line.startsWith("Traceback (most recent call last):")) {
                                sawTraceback = true
                            } else {
                                if (beforeTraceback.size == maxLines) beforeTraceback.removeFirst()
                                beforeTraceback.addLast(formatted)
                            }
                        }
                    }
                }
                val chosen = if (sawTraceback && beforeTraceback.isNotEmpty()) beforeTraceback else rawTail
                chosen.joinToString("\n")
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun truncate(line: String): String =
        if (line.length <= MAX_LINE_CHARS) line else line.take(MAX_LINE_CHARS - 1) + "…"
}
