package desktop.links

import java.io.IOException
import java.net.URI
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.concurrent.ConcurrentHashMap

/**
 * Serves identity SAMPLE-AES fMP4 as clear media for players that cannot use that HLS key format. With [aes128], also
 * whole-segment AES-128 (for yt-dlp, which hands such streams to ffmpeg when pycryptodomex is missing, and ffmpeg
 * refuses the disguised `.webp`/`.jpg` segment names many hosts use).
 */
internal class HlsDecryptor(private val aes128: Boolean = false, private val read: (String) -> ByteArray) {
    private data class Section(val init: String, val key: String)
    private class Aes(val key: String, val iv: ByteArray)
    private val sections = ConcurrentHashMap<String, Section>()
    private val aesSegments = ConcurrentHashMap<String, Aes>()
    private val inits = ConcurrentHashMap<String, ByteArray>()
    private val keys = ConcurrentHashMap<String, ByteArray>()

    /** Only remove key tags when every encrypted segment in this playlist has a supported init/key context. */
    fun prepare(playlist: String, base: String): String {
        val lines = playlist.lines()
        if (lines.none { it.startsWith("#EXT-X-KEY:") }) return playlist
        if (aes128 && lines.any { AES_128.containsMatchIn(it) }) return prepareAes128(lines, base) ?: playlist
        val pending = LinkedHashMap<String, Section>()
        var init: String? = null
        var key: String? = null
        var encrypted = false
        fun uri(line: String) = URI_ATTR.find(line)?.groupValues?.get(1)?.let { URI(base).resolve(it).toString() }
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-BYTERANGE:") -> return playlist
                line.startsWith("#EXT-X-MAP:") -> {
                    if ("BYTERANGE=" in line) return playlist
                    init = uri(line) ?: return playlist
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    if (line.substringAfter(':') == "METHOD=NONE") { key = null; continue }
                    if (!SAMPLE_AES.containsMatchIn(line) ||
                        ("KEYFORMAT=" in line && "KEYFORMAT=\"identity\"" !in line)) return playlist
                    key = uri(line) ?: return playlist
                    encrypted = true
                }
                line.isNotBlank() && !line.startsWith('#') && key != null -> {
                    val section = Section(init ?: return playlist, key)
                    val url = URI(base).resolve(line.trim()).toString()
                    pending[url] = section
                    pending[section.init] = section
                }
            }
        }
        if (!encrypted || pending.isEmpty()) return playlist
        sections.putAll(pending)
        return lines.filterNot { it.startsWith("#EXT-X-KEY:") }.joinToString("\n")
    }

    /**
     * AES-128 playlists: every segment gets its key and IV (the IV attribute, else the media sequence number) and the
     * key tags go. So does an init section that follows a key tag, which has to have the attribute. Null, leaving the
     * playlist alone, for what this doesn't handle: byte ranges, other methods, or key formats other than identity.
     */
    private fun prepareAes128(lines: List<String>, base: String): String? {
        val pending = HashMap<String, Aes>()
        var sequence = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
        var key: String? = null
        var iv: ByteArray? = null
        fun uri(line: String) = URI_ATTR.find(line)?.groupValues?.get(1)?.let { URI(base).resolve(it).toString() }
        for (line in lines) {
            when {
                line.startsWith("#EXT-X-BYTERANGE:") -> return null
                line.startsWith("#EXT-X-MAP:") -> key?.let { k ->
                    if ("BYTERANGE=" in line) return null
                    pending[uri(line) ?: return null] = Aes(k, iv ?: return null)
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    if (METHOD_NONE.containsMatchIn(line)) { key = null; iv = null; continue }
                    if (!AES_128.containsMatchIn(line) || ("KEYFORMAT=" in line && "KEYFORMAT=\"identity\"" !in line)) return null
                    key = uri(line) ?: return null
                    iv = IV_ATTR.find(line)?.groupValues?.get(1)?.let(::hexIv) ?: if (IV_ATTR.containsMatchIn(line)) return null else null
                }
                line.isNotBlank() && !line.startsWith('#') -> {
                    key?.let { k -> pending[URI(base).resolve(line.trim()).toString()] = Aes(k, iv ?: sequenceIv(sequence)) }
                    sequence++
                }
            }
        }
        if (pending.isEmpty()) return null
        aesSegments.putAll(pending)
        return lines.filterNot { it.startsWith("#EXT-X-KEY:") }.joinToString("\n")
    }

    private fun decryptAes128(url: String, aes: Aes): ByteArray {
        val key = keys.computeIfAbsent(aes.key) {
            read(it).also { bytes -> require(bytes.size == 16) { "AES-128 needs a 16-byte key" } }
        }
        val data = read(url)
        if (data.size % 16 != 0) throw IOException("it sent something else than the encrypted segment")
        fun run(padding: String) = Cipher.getInstance("AES/CBC/$padding")
            .apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(aes.iv)) }.doFinal(data)
        // PKCS7 as the spec says; some packagers leave it out.
        return try { run("PKCS5Padding") } catch (_: javax.crypto.BadPaddingException) { run("NoPadding") }
    }

    fun decrypt(url: String): ByteArray? {
        aesSegments[url]?.let { return decryptAes128(url, it) }
        val section = sections[url] ?: return null
        val key = keys.computeIfAbsent(section.key) {
            read(it).also { bytes -> require(bytes.size == 16) { "SAMPLE-AES needs a 16-byte key" } }
        }
        val init = inits.computeIfAbsent(section.init, read)
        // MP4 fragment offsets are relative to the moof. Joining the original init and segment lets the same
        // parser handle both standalone HLS fragments and indexed DASH files, preserving every byte offset.
        val bytes = if (url == section.init) init.copyOf() else init + read(url)
        val source = bytes.copyOf()
        val file = CencFile.open(key) { from, to ->
            Fetched(from, source.copyOfRange(from.toInt(), minOf(to + 1, source.size.toLong()).toInt()), source.size.toLong())
        } ?: throw CencUnsupported("SAMPLE-AES initialization is not an MP4")
        file.apply(bytes, 0, bytes.size, 0)
        return if (url == section.init) bytes else bytes.copyOfRange(init.size, bytes.size)
    }

    companion object {
        private val URI_ATTR = Regex("""\bURI="([^"]+)"""")
        private val SAMPLE_AES = Regex("""(?:[:,])METHOD=SAMPLE-AES(?:,|$)""")
        private val AES_128 = Regex("""^#EXT-X-KEY:(?:.*,)?METHOD=AES-128(?:,|$)""")
        private val METHOD_NONE = Regex("""(?:[:,])METHOD=NONE(?:,|$)""")
        private val IV_ATTR = Regex("""\bIV=0[xX]([0-9a-fA-F]+)""")

        private fun hexIv(hex: String): ByteArray? =
            hex.padStart(32, '0').takeIf { it.length == 32 }?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()

        /** The IV of a segment without one: its media sequence number, big-endian, in 16 bytes. */
        internal fun sequenceIv(sequence: Long): ByteArray = ByteArray(16).also { iv ->
            for (i in 0 until 8) iv[15 - i] = (sequence ushr (8 * i)).toByte()
        }
    }
}
