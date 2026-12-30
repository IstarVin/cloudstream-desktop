package android.webkit

/**
 * Accepted by [WebView.setWebChromeClient] and never called: Chromium runs the page's dialogs, progress and console
 * on its own. Plugins set a plain one so that Android plays video.
 */
open class WebChromeClient
