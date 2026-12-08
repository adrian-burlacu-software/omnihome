package com.phoshdroid.app.launch

import android.content.Context
import com.phoshdroid.app.proot.ProotService
import java.io.File

/**
 * Where the guest tree lives, for the Omnihome code that reads it (home screen catalog, GPU
 * detection). Omdroid 0.0.37, which the 0.1.x line is built on, keeps exactly one guest at a fixed
 * path in the Termux prefix (LauncherActivity's rootfsDir); newer Omdroid selects among staged
 * runtimes, which is why callers go through this one function.
 */
object GuestRuntimeAccess {
    fun selectedRoot(context: Context): File =
        File(context.filesDir, "usr/var/lib/proot-distro/installed-rootfs/${ProotService.DISTRO_NAME}")
}
