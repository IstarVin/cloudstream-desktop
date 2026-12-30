package com.lagradost.cloudstream3

import android.app.Activity
import com.lagradost.api.Log

/** The app's UI helpers that plugins call. There's no screen to show a toast on, so its text goes to the log. */
object CommonActivity {
    /** The screen on top, for plugins that open dialogs: none here. */
    val activity: Activity? = null

    fun showToast(message: String?, duration: Int? = null) {
        if (message != null) Log.i("Toast", message)
    }
}
