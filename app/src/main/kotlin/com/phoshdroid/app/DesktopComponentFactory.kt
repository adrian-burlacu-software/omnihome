package com.phoshdroid.app

import android.app.Activity
import android.content.Intent
import android.view.KeyEvent
import androidx.core.app.AppComponentFactory
import com.termux.x11.MainActivity

/**
 * X11's KeyInterceptor calls handleKey() directly for filtered physical keys.
 * Keep the original Android components and route those buttons through the
 * same focused mapper used by normal window dispatch.
 */
class DesktopComponentFactory : AppComponentFactory() {
    override fun instantiateActivityCompat(cl: ClassLoader, className: String, intent: Intent?): Activity {
        if (className != MainActivity::class.java.name) return super.instantiateActivityCompat(cl, className, intent)
        return object : MainActivity() {
            override fun handleKey(event: KeyEvent): Boolean =
                DesktopController.filteredKey(this, event) || super.handleKey(event)
        }
    }
}
