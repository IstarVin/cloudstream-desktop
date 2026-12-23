# Server 0.0.14

## Added

- **Sound for Dolby and DTS files in the web player.** Browsers often can't decode these formats, so such files played without sound. The server now converts the audio to stereo AAC while streaming and playback carries on from the same position. The picture is not re-encoded, and seeking, subtitles and switching audio tracks keep working.
- **A way out when the sound can't be converted.** If auto-play chose the source, the web player tries other links, starting with those from different sources. If you chose it yourself, it keeps playing and shows a notice with a shortcut to the source list.

## Known issues

- Firefox doesn't report whether a file's audio is being decoded, so files without sound are not detected or converted there. Use a Chromium-based browser, another source or mpv.
- HLS and DASH streams are not converted. If one has no playable audio, use another source or mpv.
- At most six streams can be converted at the same time.

## Upgrade notes

- Converting needs `ffmpeg` with `ffprobe` beside it. The Docker image includes both; on other installations, install them on the server (`downloads.ffmpeg_path` sets the location of `ffmpeg`).
