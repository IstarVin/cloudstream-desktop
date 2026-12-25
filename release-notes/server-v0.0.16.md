# Server 0.0.16

## Added

- **Downloads try again by themselves.** When the network, the host or the disk is the trouble, a download waits and tries again after 1, 3, 10, 30 and 60 minutes. Getting further starts the count anew, expired links are looked up again, and nothing starts on a full disk.
- The web UI shows what a download is waiting for and whether an episode is subbed or dubbed. It offers to download again when a file is gone from the server.
- Queuing a season can be cancelled in the web UI, and **Re-check** finds yt-dlp, aria2c or ffmpeg installed since the server started.

## Changed

- **Unfinished downloads are in a hidden `.cs-<number>` folder** beside the finished ones, so a media library finds only complete videos.
- Live streams can't be downloaded any more and don't offer to resume.

## Fixed

### Downloads

- **Downloads marked as done with parts missing.** This could happen after a pause, or when the host cut the connection or sent an error page. A stream that can't be fetched completely now fails and says why.
- A subtitle that can't be fetched, is empty or is a web page makes room for the next one. Saved subtitles are offered when you play the download.
- The server's internal token could be read by other users of the same machine while yt-dlp ran ffmpeg. The tools now get an address that opens only their own stream.

### Playback in mpv and the browser

- **"All links failed" after a long pause.** Stream addresses expire. When one does, the player looks the links up again and goes on with the same source at the same place, and the source isn't marked down for it.
- A video that breaks off early goes on with the next link instead of counting as watched.
- The subtitle you picked, or none, and a pause carry over to the next link.

### mpv

- **mpv no longer waits forever for a silent host.** A link that sends nothing for 15 seconds is given up, or after 45 seconds if you picked it yourself or it is the last one.
- The audio language you pick for a title carries over to its next links and episodes. Tracks switched inside mpv count as your choice too.
- You can pick a source while mpv starts. With auto-play off, the loading screen says which key does it.

### Web player

- While the server can't be reached, the player waits for it and goes on with the same link.
- Space plays and pauses after you clicked a button, the controls hide after use with the mouse, and the playback speed stays for the next link.
- iPhone: the fullscreen button works. The volume slider is hidden on iPhone and iPad, where only the device's buttons change the volume.

### Streams and plugins

- More DASH and HLS streams play, among them DASH manifests with a `BaseURL`, playlists that start with a byte order mark, and segments hidden behind JPEG, GIF or WebP pictures.
- Some files encrypted with `cbcs` were decrypted wrongly.
- Plugins that run a script in the browser to find a stream get its result once the page's player is ready. Before, the script ran only once, when the page had loaded.
- After a start, opening a title waits up to 30 seconds for its plugin to load instead of failing.

## Notes

- Videos already saved with parts missing aren't repaired. Delete them and download them again.
- Unfinished HLS downloads from server 0.0.15 or earlier start over. Direct files go on where they stopped if the host allows it.
