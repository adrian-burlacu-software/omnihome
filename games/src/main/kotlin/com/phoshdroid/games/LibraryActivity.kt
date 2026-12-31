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
            check(GameLink.partner(this, GameLink.library) != null)
            startActivity(Intent(GameLink.ACTION).setComponent(GameLink.library)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: RuntimeException) {
            Toast.makeText(this, R.string.missing_home, Toast.LENGTH_LONG).show()
        }
        finish()
    }
}
