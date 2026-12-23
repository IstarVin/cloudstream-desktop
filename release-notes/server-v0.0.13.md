# Server 0.0.13

## Added

- **The web player starts audio in the title's original language** when a stream has several tracks: Japanese for anime, Chinese rather than a Hindi dub, and English when you picked the dubbed version of an episode. A track you choose yourself is kept for that title's other episodes and sources. mpv still plays the file's default track.
- **English subtitles inside HLS and DASH streams** are shown automatically in the web player, as those in MKV files already were. Subtitles you chose or turned off stay that way.

## Changed

- Startup and repo changes no longer wait for automatic plugin updates to download; they run in the background.
- After a plugin is updated or reloaded, streams and links already using it keep working.
- Only one server can use a data directory at a time (see the upgrade notes).

## Fixed

- **Downloads could damage or delete videos you kept.** Downloading an episode again after removing it with "Keep files" wrote the new video into the old file, and stopping, clearing or deleting a download that had no file of its own could delete a kept one. A new download now gets its own file name.
- Replacing a download checks the new source before deleting the old file, so an expired link no longer loses it.
- Resuming or retrying a download that is still stopping now works, and a download no longer retries forever when a plugin cancels its own request.
- Automatic updates no longer reinstall a plugin version you rolled back from. Updating it yourself still does.
- Requests no longer fail now and then while a plugin is reloading.
- HLS segments hidden behind a tiny PNG are also recognised when the host answers with a partial response, as it can for ffmpeg.
- Playing a downloaded title offline checks that the requested item belongs to that title.
- Web UI: "Delete all" can be retried after some deletions fail, toasts stay while you point at them or focus them, a lost downloads connection is noticed and reopened after 40 seconds, and tabs no longer hold that connection when downloads are turned off.

## Upgrade notes

- A second server started with the same data directory, even on another port, now waits 12 seconds for the first to stop and then exits. It used to stop the first server's running downloads. To run two servers side by side, give each its own `XDG_DATA_HOME`.
