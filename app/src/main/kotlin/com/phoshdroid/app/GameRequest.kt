package com.phoshdroid.app

import java.io.File
import java.nio.file.Files

/** Delivered after successful Desktop handover. Never write commands or follow guest links. */
internal object GameRequest {
    fun enqueue(files: File): Boolean {
        var dir = files
        for (name in listOf("usr", "tmp", "omarchy-runtime")) {
            dir = File(dir, name)
            if (Files.isSymbolicLink(dir.toPath()) || !dir.isDirectory) return false
        }
        return try {
            val request = File(dir, "open-games")
            request.createNewFile() || (!Files.isSymbolicLink(request.toPath()) && request.isFile)
        } catch (_: java.io.IOException) {
            false
        }
    }
}
