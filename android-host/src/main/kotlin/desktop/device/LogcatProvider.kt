package desktop.device

import android.util.Log
import org.slf4j.ILoggerFactory
import org.slf4j.IMarkerFactory
import org.slf4j.Logger
import org.slf4j.Marker
import org.slf4j.event.Level
import org.slf4j.helpers.BasicMarkerFactory
import org.slf4j.helpers.LegacyAbstractLogger
import org.slf4j.helpers.MessageFormatter
import org.slf4j.helpers.NOPMDCAdapter
import org.slf4j.spi.MDCAdapter
import org.slf4j.spi.SLF4JServiceProvider
import java.util.concurrent.ConcurrentHashMap

/** Sends what `:core` and its libraries log to logcat, from "info" up. Found through META-INF/services. */
class LogcatProvider : SLF4JServiceProvider {
    private val loggers = ConcurrentHashMap<String, Logger>()
    private val factory = ILoggerFactory { name -> loggers.getOrPut(name) { LogcatLogger(name) } }
    private val markers = BasicMarkerFactory()
    private val mdc = NOPMDCAdapter()

    override fun getLoggerFactory(): ILoggerFactory = factory
    override fun getMarkerFactory(): IMarkerFactory = markers
    override fun getMDCAdapter(): MDCAdapter = mdc
    override fun getRequestedApiVersion(): String = "2.0.99"
    override fun initialize() = Unit
}

private class LogcatLogger(loggerName: String) : LegacyAbstractLogger() {
    private val tag = "CS." + loggerName.substringAfterLast('.')

    init {
        name = loggerName
    }

    override fun isTraceEnabled() = false
    override fun isDebugEnabled() = false
    override fun isInfoEnabled() = true
    override fun isWarnEnabled() = true
    override fun isErrorEnabled() = true
    override fun getFullyQualifiedCallerName(): String? = null

    override fun handleNormalizedLoggingCall(level: Level, marker: Marker?, message: String?, arguments: Array<out Any?>?, throwable: Throwable?) {
        val text = MessageFormatter.basicArrayFormat(message, arguments).orEmpty()
        val priority = when (level) {
            Level.ERROR -> Log.ERROR
            Level.WARN -> Log.WARN
            else -> Log.INFO
        }
        Log.println(priority, tag, if (throwable == null) text else text + "\n" + throwable.stackTraceToString())
    }
}
