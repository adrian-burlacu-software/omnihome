package com.phoshdroid.games

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.phoshdroid.window.GameLink

/** Navigation only. Never forward the caller's action, data or extras to Home. */
class LibraryActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            val target = checkNotNull(GameLink.resolveLibrary(this))
            startActivity(Intent(GameLink.ACTION).setComponent(target)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            Toast.makeText(this, R.string.missing_home, Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
