# Server 0.0.8

## Added

- Server-side downloads for episodes and movies, with a persistent queue that supports pause, resume, retry, cancel, reorder and recovery after a restart. Links are picked with your Download source profile, or you can download a specific link from the sources sheet.
- Downloads use `aria2c` for plain files and `yt-dlp` with `ffmpeg` for HLS streams. Subtitles can be saved next to the video. HLS streams encrypted with AES-128 are supported.
- Web UI: a Downloads page with live progress, download buttons on episodes, movies and sources, a Downloads section in Settings, and a "Download season" / "Download all" button in the episode list. The button skips episodes that are already queued or downloaded, and asks first for seasons over 12 episodes.
- Downloaded episodes appear as a "Downloaded" source that is played first by mpv, the web player and Android. The remote sources stay as the fallback.
- New `[downloads]` keys in `config.toml` (`enabled`, `path`, `yt_dlp_path`, `aria2c_path`, `ffmpeg_path`, `concurrent`, `connections`, `subtitles`).

## Upgrade

- Install `yt-dlp` and `aria2c` on the server to use downloads, plus `ffmpeg` to remux HLS into `.mkv`; the UI says what is missing. Downloads are off when `downloads.enabled = false`.
- Files go to `$CLOUDSTREAM_DOWNLOAD_DIR`, else your XDG download folder plus `/Cloudstream`, else `~/Downloads/Cloudstream`.
- The Docker image includes the tools and stores downloads in `/downloads`, which `docker-compose.yml` mounts as a volume. Mount a host folder there to reach the files, and make it writable by the container user; the entrypoint warns when it isn't.
