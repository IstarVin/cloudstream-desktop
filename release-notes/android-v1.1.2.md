# Android 1.1.2

## Added

- **Sync between servers.** This device and your desktop servers can share their history, watched episodes, library, plugin repos, plugins and their settings, source profiles and playback settings. They do so through a [hub](https://github.com/IstarVin/cloudstream-desktop/blob/main/hub/README.md), a Cloudflare Worker you host yourself. Connect in **Settings → Sync**, starting with the server whose data you want everywhere.
- **Drag the remote's progress bar and the player follows,** as it does when you swipe in the player.

## Changed

On This device:

- Starting is lighter: plugin repos are read again only after 6 hours, not at every start.
- A search starts 4 to 12 plugins at a time instead of all at once, and slow ones don't hold up the rest.
- Downloads use less memory, share their connections, and take turns while a video plays.
- Downloads that are only waiting no longer keep the device awake (Android 14 and newer) or start this device's server at every launch.

Everywhere:

- Slow answers, such as Home's rows, no longer hold up a title you open.
- Home stops asking the server for news while it is out of sight. On TV, the large titles at the top rest after two rounds without a key press.

## Fixed

- A download that ran out of memory waits before its next try instead of starting again at once.
- Before Android 14, the device could fall asleep while a large download was put together or copied to a slow drive.

## Known limits

- None of this has been tested on a real phone or TV yet, only on emulators and in automated tests.

## Notes

- Needs Android 8.0 or newer, as before.
- **With a server, update it to 1.1.2** to use Sync there and to have mpv follow the progress bar smoothly. A device you control needs 1.1.2 too.
- The hub keeps plugin settings, which can include logins, unencrypted in your Cloudflare account. A switch in Sync leaves them out.
