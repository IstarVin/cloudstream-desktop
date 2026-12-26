# Android 0.2.0

## Added

- **The app works without a server.** Choose **Use without a server** when you first open it, or **This device** under **Switch server**. Plugins then run on the phone or TV itself: add a repository, turn on plugins, and browse and watch as usual.
- **A fallback when your server can't be reached.** The app offers to use this phone or TV instead, and **Switch back** on Home once the server answers again. It never switches by itself.
- **Your server's setup comes with you.** While you use a server, the app keeps an encrypted copy of its plugin repositories, enabled plugins and playback settings, and applies it the first time you use **This device**. You can copy it again from the Plugins page. Plugin settings can hold logins, so they are copied only after you turn on **Copy plugin settings too**.
- **Plugins that declare no settings can be set up in the app.** Until now that took the web app.
- The licenses of the app and its libraries are under **Settings → App updates**.

## Changed

- The search's type filters, and the plugin list's find field and filters, are compact pills.
- Episode rows have more room inside their tinted background.
- QR codes are read with a different library (ZXing), and the app is now distributed under the GPL-3.0. The source code stays under the MIT License.

## Fixed

- **TV:** picking a source or a subtitle in the player moves to **Apply**, so the remote no longer has to walk down the rest of the list.

## About This device

- **It has been tried on emulators only,** not yet on a real phone or TV.
- History and the library are separate from your server's and are not synced.
- Downloads, casting, playing in mpv and the browser checks on the server are not available.
- Some plugins need a recent Android System WebView. If Android closes the WebView while a plugin is loading a page, the app can close too.

## Notes

- Needs Android 8.0 or newer, as before.
- Works with the same servers as 0.1.3.
