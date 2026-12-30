package com.lagradost.cloudstream3

import com.lagradost.api.Log

/** The app's UI helpers that plugins call. There's no screen to show a toast on, so its text goes to the log. */
object CommonActivity {
    fun showToast(message: String?, duration: Int? = null) {
        if (message != null) Log.i("Toast", message)
    }
}
