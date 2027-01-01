# Android 1.1.4

## Added

- **Your own movies and shows** appear as a source called **Local**. Add folders in Settings → Local files: under **This device** they are the phone's own, including a card or USB drive, and with a desktop server they are that computer's. Each folder can be a section on Home.
  - Titles get posters, descriptions, cast and episode names from TMDB. There is nothing to set up, and you can enter an API key of your own. Titles that could be several things are listed for you to pick, and any match can be changed.
  - Videos that TMDB has no picture for show a frame of the video instead.
  - History and bookmarks of these files stay on the server that has them, and do not sync.
- **Downloads on This device show as a Live Update** from Android 16 on: pinned at the top of the notification shade and lock screen, with a chip in the status bar. Older Android shows an ordinary notification with the poster, time left and speed. A paused download offers **Resume**, and a finished one **Watch**.
- **The player's episode list shows** each episode's picture, progress, length, air date and plot, one season at a time with a season picker.

## Changed

- Tapping a Home section's name opens its full list, like **View all**.
- A title's logo or name now scrolls with the backdrop and moves into the header just before it would be covered.
- **Clearing recent searches asks first.**
- The source picker's links for managing sources are smaller and quieter.

## Fixed

Downloads on This device:

- Encrypted streams on slow connections now finish instead of giving up after a minute.
- A stream needs twice its size while it is put together. A download that clearly will not fit now stops early, and one resumed with enough room is no longer refused.
- Separate audio downloads along with the picture, so the size and time left are no longer overstated.
- The notification's buttons work with the app closed.

## Known limits

- Local files have been tried on one phone, before pictures from videos and lookups without a key were added. TV, SD cards and USB drives are untried.
- A TV without Android's folder picker cannot add folders of its own.
- From Android 11, the whole storage and the Download folder itself cannot be picked, only folders inside them.
- The Live Update and the new episode list have not been checked on a real phone or TV.

## Notes

- Needs Android 8.0 or newer, as before.
- When TMDB takes no key or cannot be reached, the names of your titles are sent to `db.wecollege.net`, a third party's mirror of it. You can turn lookups off in Settings → Local files.
- The Local files page needs server 1.1.4 when you use a desktop server. Everything else works with a 1.1.3 server.

This product uses the TMDB API but is not endorsed or certified by TMDB.
