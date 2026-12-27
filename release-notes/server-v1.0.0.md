# Server 1.0.0

## Added

All of these are in the web app.

- **Lock the held speed.** On a touch screen, hold the video for the faster speed and swipe up to keep it after you let go. Hold again and swipe down to unlock.
- **Choose how far a swipe seeks,** from 30 seconds to 20 minutes or the whole video, with **Full-width swipe seeks** in the player settings. It stays at 3 minutes unless you change it.
- **Recent searches.** The search page lists your last 8 searches, saved in each browser. They can be removed one by one.
- **Posters open full screen** when you click the one beside a title's name.

## Changed

- **The web player has a new layout.** The title is at the top, the time stands at the two ends of the timeline, and the buttons under it are icons alone. The volume slider and the volume, brightness and speed overlays are redrawn.
- A long title that is cut short opens in full on a tap, in the player and, in narrow windows, on its page.
- Sub always comes before Dub, and that switch and the one for History and Bookmarks are slimmer.
- In narrow windows, the button that downloads a whole season says **All** or **Season**.
- On phones, the **See all** page of a row with landscape cards shows two across.

## Fixed

- A very long title no longer fills a phone's screen and runs under the buttons while the player loads.
- A row in Downloads no longer changes height while it downloads.

## Upgrading

- **Back up the database if you may want to go back.** This version updates it when it first starts, and 0.2.0 can't open it afterwards.
- No settings need changing, and Android 0.2.0 still works with this server.
