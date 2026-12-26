package desktop.auth

import java.security.MessageDigest
import java.security.SecureRandom

internal object Secrets {
    val rng = SecureRandom()
    fun random(bytes: Int = 32): String = ByteArray(bytes).also(rng::nextBytes).hex()
    fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).hex()
    fun equal(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
}
