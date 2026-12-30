package android.content.pm

/** What plugins ask to tell a TV from a phone. */
open class PackageManager {
    /** A desktop has none of Android's features. */
    fun hasSystemFeature(@Suppress("UNUSED_PARAMETER") name: String): Boolean = false
}
