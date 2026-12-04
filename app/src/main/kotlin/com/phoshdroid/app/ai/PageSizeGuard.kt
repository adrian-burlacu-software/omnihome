package com.phoshdroid.app.ai

import java.util.Locale

/** Whether a backend may start on a kernel with a given memory page size. */
sealed class PageSizeDecision {
    data object Allowed : PageSizeDecision()

    data class Refused(
        val message: String,
    ) : PageSizeDecision()
}

/**
 * The page-size guard for the llama.cpp backend.
 *
 * The smolmaxxing pager in `llama-server` overlays expert pages with `mmap(MAP_FIXED)` at 4 KiB
 * boundaries (`MP_PG = 4096` in `moe-pager-tv.inc`) and asserts on the result, so on a 16 KiB-page
 * kernel (an Android 15+ option) it aborts while loading the model. The app decides before starting
 * and says why in plain words; `omdroid-ai.sh` repeats the check with `getconf PAGESIZE` for any other
 * way in. TensorFold does not use the pager and is never refused here.
 */
object PageSizeGuard {
    const val PAGER_PAGE_SIZE_BYTES: Long = 4096L

    fun decide(
        backend: InferenceBackend,
        pageSizeBytes: Long,
        modelName: String? = null,
    ): PageSizeDecision {
        if (backend != InferenceBackend.LLAMACPP) return PageSizeDecision.Allowed
        if (pageSizeBytes == PAGER_PAGE_SIZE_BYTES) return PageSizeDecision.Allowed
        val subject = modelName?.takeIf { it.isNotBlank() } ?: "This model"
        val message =
            if (pageSizeBytes <= 0L) {
                "$subject cannot start: the phone's memory page size could not be read, and the llama.cpp " +
                    "expert pager only works with 4 KiB pages."
            } else {
                String.format(
                    Locale.US,
                    "%s cannot run on this phone: its kernel uses %s memory pages, and the llama.cpp expert pager " +
                        "in this build only works with 4 KiB pages (it would abort while loading the model). " +
                        "TensorFold models are not affected.",
                    subject,
                    describe(pageSizeBytes),
                )
            }
        return PageSizeDecision.Refused(message)
    }

    /**
     * The entries that can run on a kernel with [pageSizeBytes] pages. The picker shows only these: an
     * entry that can never start on this phone is worse than no entry, the more so behind a 22 GB download.
     */
    fun runnableModels(
        models: List<ModelEntry>,
        pageSizeBytes: Long,
    ): List<ModelEntry> = models.filter { decide(it.backend, pageSizeBytes) == PageSizeDecision.Allowed }

    private fun describe(bytes: Long): String = if (bytes % 1024L == 0L) "${bytes / 1024L} KiB" else "$bytes-byte"
}
