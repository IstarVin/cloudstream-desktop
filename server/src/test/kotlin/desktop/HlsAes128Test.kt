package desktop

import desktop.links.HlsDecryptor
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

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
    fun leavesAes128AloneUnlessAskedAndSkipsByteRanges() {
        val playlist = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:4,\ns.ts\n"
        assertEquals(playlist, HlsDecryptor { error("no reads") }.prepare(playlist, "https://h/x.m3u8"))
        val ranged = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXT-X-BYTERANGE:100@0\n#EXTINF:4,\ns.ts\n"
        assertEquals(ranged, HlsDecryptor(aes128 = true) { error("no reads") }.prepare(ranged, "https://h/x.m3u8"))
    }
}
