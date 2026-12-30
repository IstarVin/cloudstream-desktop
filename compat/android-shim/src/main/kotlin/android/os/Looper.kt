package android.os

import desktop.compat.DesktopMain

/** The one message loop the desktop has: the "main" thread that also serves `Dispatchers.Main` ([DesktopMain]). */
class Looper private constructor() {
    fun isCurrentThread(): Boolean = DesktopMain.isMainThread

    companion object {
        private val main = Looper()

        @JvmStatic
        fun getMainLooper(): Looper = main

        /** Null off the main thread, as on Android for a thread without a loop. */
        @JvmStatic
        fun myLooper(): Looper? = main.takeIf { DesktopMain.isMainThread }
    }
}
