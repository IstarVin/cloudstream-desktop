package android.app

import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory

/** What plugins ask to size their work to the device: without it they take this for a low-end one. */
open class ActivityManager {
    class MemoryInfo {
        @JvmField var availMem = 0L
        @JvmField var totalMem = 0L
        @JvmField var lowMemory = false
    }

    fun getMemoryInfo(outInfo: MemoryInfo) {
        val system = ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean
        outInfo.totalMem = system.totalMemorySize
        outInfo.availMem = system.freeMemorySize
    }
}
