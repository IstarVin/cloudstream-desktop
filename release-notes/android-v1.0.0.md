# Android 1.0.0

## Added

- **Downloads work on This device.** Episodes and films are saved on the phone or TV without a server, and play without a connection.
  - They wait for Wi-Fi unless you turn off **Download only on Wi-Fi** under **Settings → Downloads**.
  - They go on in the background, and after you switch to a server, until the queue is empty.
  - They are kept in the app's own folder, which is deleted with the app. **Save to Downloads** makes a copy that stays, or pick a **Download folder**, such as one on an SD card, and finished downloads move there.
- **Lock the held speed.** While holding the video for the faster speed, swipe up to keep it after you let go. Hold again and swipe down to unlock.
- **Choose how far a swipe seeks,** from 30 seconds to 20 minutes or the whole video, with **Full-width swipe seeks** in the player settings. It stays at 3 minutes unless you change it.
- **An episode's details on a long press:** its picture, progress and whole plot, above the usual actions.
- Recent searches can be removed one by one. On TV, press right to reach the X.

## Changed

- **The player has a new layout.** The title is at the top, the time stands at the two ends of the timeline, and the buttons under it are icons alone (TV keeps their names). Seeking, double taps and the held speed have new overlays.
- A long title that is cut short, in the player or on its page, opens in full on a tap. This doesn't apply to TV.
- Sub and Dub are one slim switch with Sub first, in the style of History and Bookmarks.
- Episode rows show the episode number on the picture, or in its place when there is none.
- The button that downloads a whole season says **All** or **Season** on phones, and the icons on episodes are smaller.
- A Home row with landscape cards keeps them on its **See all** page.
- Home no longer shows a row while plugins load.

## Fixed

- Posters load from image hosts that refused the app's requests.
- A row in Downloads no longer changes height while it downloads.
- A long centered title keeps its last line centered, with its "…".

## Known limits

- **Downloads on This device have been tested on emulators only,** not yet on a real phone or TV, a real SD card or USB drive, or with downloads from real sites.
- Some streams with Dolby or MP3 sound can't be saved on This device. The download then tries the next link.
- Moving a finished download to a picked folder needs room for it twice for a moment.
- History and the library on This device are still separate from your server's. Casting and playing in mpv are not available there.

## Notes

- Needs Android 8.0 or newer, as before.
- Works with the same servers as 0.2.0. No server update is required.
