# Android 0.0.12

## Added

- Seeking in MKV videos whose host ignores `Range` requests. The app now checks how the host serves the file and, for Matroska files that can only be read front to back, plays from a single download kept in the app cache. You can seek as far as the file has arrived. Before, every seek restarted the download from the beginning.

## Changed

- The subtitle picker groups files by language: English first, then other languages by name. Within each group the current link's source comes first and is marked "this source". Embedded tracks are listed under "In the stream".
- Automatic subtitle choice prefers English, then the link's own source.

## Known issues

- On hosts that ignore `Range`, you can't seek past the part of an MKV that has already downloaded. Non-MKV files on such hosts still play as before.
