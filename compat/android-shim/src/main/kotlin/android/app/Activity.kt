package android.app

import android.content.Context

/** There is no screen, so there is never one of these. Plugins ask for it to show dialogs and captcha pages. */
abstract class Activity : Context()
