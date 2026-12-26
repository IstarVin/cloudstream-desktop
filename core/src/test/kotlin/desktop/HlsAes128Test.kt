package desktop

import desktop.links.HlsDecryptor
import desktop.links.StreamProxy
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HlsAes128Test {
    private val key = ByteArray(16) { (it * 7).toByte() }
    private fun encrypt(data: ByteArray, iv: ByteArray): ByteArray =
        Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }.doFinal(data)

    @Test
    fun decryptsSegmentsWithExplicitAndSequenceIvs() {
        val clear0 = ByteArray(1000) { 0x47 }
        val clear1 = ByteArray(777) { it.toByte() }
        val explicit = ByteArray(16) { 0x11 }
        val data = mapOf(
            "https://cdn.example/key.bin" to key,
            "https://cdn.example/a/seg-0.webp" to encrypt(clear0, explicit),
            "https://cdn.example/a/seg-1.jpg" to encrypt(clear1, HlsDecryptor.sequenceIv(41)),
        )
        val playlist = """
            #EXTM3U
            #EXT-X-MEDIA-SEQUENCE:40
            #EXT-X-KEY:METHOD=AES-128,URI="/key.bin",IV=0x11111111111111111111111111111111
            #EXTINF:4,
            seg-0.webp
            #EXT-X-KEY:METHOD=AES-128,URI="/key.bin"
            #EXTINF:4,
            seg-1.jpg
            #EXT-X-ENDLIST
        """.trimIndent()
        val d = HlsDecryptor(aes128 = true) { data.getValue(it) }
        val prepared = d.prepare(playlist, "https://cdn.example/a/index.m3u8")
        assertFalse("#EXT-X-KEY" in prepared)
        assertContentEquals(clear0, d.decrypt("https://cdn.example/a/seg-0.webp"))
        assertContentEquals(clear1, d.decrypt("https://cdn.example/a/seg-1.jpg"))
        assertNull(d.decrypt("https://cdn.example/a/other.ts"))
    }

    @Test
    fun decryptsTheHeaderOfAnMp4StreamToo() {
        val header = "    ftypisom".toByteArray() + ByteArray(600)
        val iv = ByteArray(16) { 0x22 }
        val data = mapOf("https://h/key" to key, "https://h/init.mp4" to encrypt(header, iv), "https://h/s0.m4s" to encrypt(ByteArray(500) { 5 }, iv))
        fun playlist(iv: String) = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"$iv\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\ns0.m4s\n#EXT-X-ENDLIST"
        val d = HlsDecryptor(aes128 = true) { data.getValue(it) }
        val prepared = d.prepare(playlist(",IV=0x22222222222222222222222222222222"), "https://h/x.m3u8")
        assertFalse("#EXT-X-KEY" in prepared)
        assertTrue("#EXT-X-MAP:URI=\"init.mp4\"" in prepared)
        assertContentEquals(header, d.decrypt("https://h/init.mp4"))
        assertContentEquals(ByteArray(500) { 5 }, d.decrypt("https://h/s0.m4s"))
        // It has no number to go by, unlike a segment, so without an IV there is no telling.
        assertEquals(playlist(""), HlsDecryptor(aes128 = true) { error("no reads") }.prepare(playlist(""), "https://h/x.m3u8"))
        // In front of the key tag it isn't encrypted.
        val clear = "#EXTM3U\n#EXT-X-MAP:URI=\"clear.mp4\"\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:4,\ns0.m4s\n#EXT-X-ENDLIST"
        val c = HlsDecryptor(aes128 = true) { data.getValue(it) }
        assertFalse("#EXT-X-KEY" in c.prepare(clear, "https://h/x.m3u8"))
        assertNull(c.decrypt("https://h/clear.mp4"))
    }

    @Test
    fun leavesAes128AloneUnlessAskedAndSkipsByteRanges() {
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\ns.ts\n"
        assertEquals(playlist, HlsDecryptor { error("no reads") }.prepare(playlist, "https://h/x.m3u8"))
        val ranged = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXT-X-BYTERANGE:100@0\n#EXTINF:4,\ns.ts\n"
        assertEquals(ranged, HlsDecryptor(aes128 = true) { error("no reads") }.prepare(ranged, "https://h/x.m3u8"))
    }

    /** The proxy looks a segment up by the address it is asked for, which is one that OkHttp has been through. */
    @Test
    fun addressesWithStrangeCharactersAreFoundAgain() {
        val iv = HlsDecryptor.sequenceIv(0)
        val data = mapOf("https://h/a/my%20key%7C1?t=[x]" to key, "https://h/a/seg%20%7B1%7D.ts?s=a|b" to encrypt(ByteArray(500) { 5 }, iv))
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"my key|1?t=[x]\"\n#EXTINF:4,\nseg {1}.ts?s=a|b\n#EXT-X-ENDLIST"
        val base = "https://h/a/x.m3u8?sig=a|b c"
        val d = HlsDecryptor(aes128 = true) { data.getValue(it) }
        val segment = StreamProxy().rewrite(d.prepare(playlist, base), base, "tok").lines().single { it.startsWith("/proxy/") }
        assertContentEquals(ByteArray(500) { 5 }, d.decrypt(String(Base64.getUrlDecoder().decode(segment.split('/')[3]))))
    }
}
