package desktop.device

import android.graphics.BitmapFactory
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import desktop.device.local.PickedFolders
import desktop.device.local.VideoFrames
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pictures taken from videos in folders that another app keeps. */
@RunWith(AndroidJUnit4::class)
class VideoFramesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val root = File(context.cacheDir, "frames")
    private val picture = File(context.cacheDir, "frame.jpg")
    private val storage = PickedFolders(context)

    @Before
    fun clean() {
        root.deleteRecursively()
        root.mkdirs()
        picture.delete()
        instrumentation.context.assets.open("video/clip.mp4").use { from -> File(root, "clip.mp4").outputStream().use(from::copyTo) }
        File(root, "notes.mp4").writeText("not a video")
        TestDocuments.root = root
        TestDocuments.plain = true
        TestDocuments.away = false
    }

    private fun location(name: String) =
        storage.children(storage.check(DocumentsContract.buildTreeDocumentUri("desktop.device.test.documents", "/").toString())).single { it.name == name }.location

    @Test
    fun aFrameOfAVideoIsMadeSmaller() {
        assertTrue(VideoFrames(context).grab(location("clip.mp4"), picture, 960))
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(picture.path, it) }
        assertEquals(960 to 540, size.outWidth to size.outHeight)
    }

    @Test
    fun whatIsNoVideoGivesNoPicture() {
        assertFalse(VideoFrames(context).grab(location("notes.mp4"), picture, 960))
    }
}
