# Server 0.0.12

## Added

- **Automatic plugin updates.** In repo mode the server installs newer versions of installed plugins at startup and every few hours. It's on by default; turn it off with the switch in the plugin settings (web and Android) or `plugins.auto_update = false` in `config.toml`.
- **Downloaded titles play offline.** If a title's plugin is uninstalled or its site can't be reached, the downloaded episodes still open and play (in the web UI, mpv and cast), with next-up working among them. Bookmarks work for these titles too.
- **Downloads page** improvements in the web UI: multi-select with bulk actions, an active-download count on the nav item, "Already queued/downloaded" feedback with a View action, a Re-check button when download tools are missing, and a Retry state when the first connection fails. Season downloads explain failed or paused episodes and show queuing progress. Finished downloads play in the chosen player, and a download can be replaced by one from a source you pick.
- **Toasts** show a detail line and an icon (the download toast names the title and episode), have restyled buttons and a countdown bar, and pause while hovered or focused.

## Changed

- The download queue is sturdier. Link loading keeps the links that resolved rather than timing out first, and a retry wraps back to earlier links. After a restart, rows go back to pending before plugins load. Partial files, including yt-dlp's `.temp.mkv`, are removed when a download is deleted. A finished video stays done if it's paused or stopped while subtitles are saved. Each download keeps the same folder and file name once it starts. Stream proxy links for a long download no longer expire 12 hours after they were created; they expire 12 hours after last use.
- Download tools (yt-dlp, aria2c, ffmpeg) are recorded and cleaned up after a crash. aria2 errors are shown as short messages with no URLs in them.
- Episodes of title types that aren't episode-based (NSFW, Others…) now download into `<Type>/<Title>/` like other series, rather than loose in the type folder. Movies stay flat.
- The download stream filters NSFW titles using the current setting on every update.

## Fixed

- Cloudflare checks that Chromium had already been refused on are solved again. The refused `cf_clearance` cookie was being reused instead of discarded, so the check never passed (seen on javfc2.xyz).
- Hosts that put a tiny PNG in front of every HLS segment no longer produce broken downloads. The proxy serves such segments as video, and a download whose result is under a tenth of the data fetched (once at least 4 MiB came in) now fails and moves on to the next link rather than finishing as a near-empty "done" file.

## Upgrade notes

- The database gains two migrations (download folders and file names, and episode dub labels). After upgrading, an older server can't open the database, so back up `cloudstream.db` in the data directory (`~/.local/share/cloudstream-desktop/`, or `/data/cloudstream-desktop/` in Docker) before upgrading if you might roll back.
