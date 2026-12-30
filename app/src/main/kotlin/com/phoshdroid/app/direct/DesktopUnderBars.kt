package com.phoshdroid.app.direct

/**
 * Omnihome: the desktop runs under Android's status and navigation bars instead of between them,
 * so its wallpaper shows through the bars. The space the bars and a display cutout cover goes to
 * [listener] instead (ProotService publishes it to the guest), so the guest keeps windows and
 * panels clear of it.
 */
object DesktopUnderBars {
    /** Receives the space Android's bars and cutout take over the desktop. */
    fun interface ReservedListener {
        /**
         * Surface pixels each edge loses to Android's bars or a display cutout, and the size of
         * the surface those pixels are measured in.
         */
        fun reserved(top: Int, right: Int, bottom: Int, left: Int, surfaceWidth: Int, surfaceHeight: Int)
    }

    @Volatile var listener: ReservedListener? = null
}
