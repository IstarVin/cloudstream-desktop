# Server 1.1.2

## Added

- **Sync between servers.** Connected servers share their history, watched episodes, library, plugin repos, plugins and their settings, source profiles and playback settings. They do so through a [hub](https://github.com/IstarVin/cloudstream-desktop/blob/main/hub/README.md), a Cloudflare Worker you host yourself. Connect in **Settings → Sync**, starting with the server whose data you want everywhere. The others then ask whether to take that data or merge, and save a backup first.
- **Drag the remote's progress bar and the player follows.** This works from the web and Android apps, with mpv, a browser tab or the Android player.
- **StreamPlay and PPVst load,** and so may other plugins that failed for the same reasons.

## Changed

- `.cs3` plugins are converted in a process of their own, which may use up to half of the machine's memory and at most 5 GB. The largest plugins need 3 to 4 GB while they convert.

## Fixed

- A download that ran out of memory waits before its next try instead of starting again at once.

## Removed

- **Signing in through the authentication Worker.** Every server now signs devices in itself. `CLOUDSTREAM_AUTH_URL` and `CLOUDSTREAM_AUTH_SECRET` do nothing any more.

## Known limits

- Sync has not been tested in Safari or Firefox.
- Dragging the remote's progress bar has not been tried with a real phone or a network stream.
- Some of StreamPlay's own sources may return nothing, and its settings can't be opened on the server.

## Upgrading

- **If you signed in through the Worker,** every device is signed out once. The server's log has a link to sign in again. Remove the two variables above, and keep the old Worker until all your servers are updated.
- **Back up the database if you may want to go back.** This version updates it when it first starts, and 1.1.1 can't open it afterwards.
- Installed `.cs3` plugins are converted again once.
- The hub needs a Cloudflare account with Workers Paid. It keeps plugin settings, which can include logins, unencrypted in that account; each server has a switch to leave them out. Only give keys to servers you trust, because a key can add plugins to all of them.
