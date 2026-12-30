package androidx.fragment.app

import android.app.Activity

/** What plugins cast the Context to before showing a dialog: the cast has to fail, not the class be missing. */
abstract class FragmentActivity : Activity()
