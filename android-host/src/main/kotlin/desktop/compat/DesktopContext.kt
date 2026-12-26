package desktop.compat

import android.annotation.SuppressLint
import android.content.Context

/** What the plugins' app classes (`CloudStreamApp`, `DataStore`) need of the desktop's class of this name, on Android. */
@SuppressLint("StaticFieldLeak") // Always made from the application context.
object DesktopContext {
    const val APP_PREFS = "app"

    lateinit var app: Context
}
