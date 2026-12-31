# Android 1.1.3

## Changed

- **Quality badges on posters** use the usual words, such as 4K, Blu-ray and Cam. 4K and HDR are in white, and cinema copies in the warning color.
- **A title's logo shrinks into the header as you scroll,** on phones and other narrow screens.
- Sync backups stay folded until you open them.
- Plugin lists no longer say how many NSFW plugins are not listed.

Lighter on the battery and on TV boxes:

- The app no longer asks for browser checks while it is hidden or the player is in front.
- A server that can't be reached is tried less and less often, and a remote control session without its server ends after a minute.
- While no device controls this player, it sends its position every 5 seconds instead of twice a second.
- Home keeps two featured pictures in memory at full size instead of five. On a 1080p TV that is 16 MB instead of 32.
- The app's own code is now compiled ahead, which should make starting and scrolling smoother. A downloaded update gets this only after Android has compiled it, usually while the device is idle and charging.

## Fixed

- The remote control notification no longer stays after mpv has finished a film.
- A title's name no longer flashes before its logo loads.
- On TV, a title's loading screen reaches under the side rail, as the page does.
- Before Android 12, an upright poster standing in for a missing backdrop on wide screens is now blurred.

## Known limits

- None of this has been tested on a real phone or TV yet, only on emulators and in automated tests.

## Notes

- Needs Android 8.0 or newer, as before.
- Works with a 1.1.2 server. Server 1.1.3 also sends mpv's position less often to the phone controlling it.
