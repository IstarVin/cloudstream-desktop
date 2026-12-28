# Server 1.1.0

## Added

All of these are in the web app.

- **Sync subtitles by ear.** Press **Sync** beside the subtitles, then pick the line you hear and it starts now. Buttons move all lines by 0.1 or 1 second. Each subtitle keeps its own delay until the episode changes.
- **Choose the source of a download.** Hold a download button, right-click it or press the menu key to pick the source to download from. A film's button also offers it in a menu.
- **Make your own source profiles.** Add up to 20, delete down to one, or copy another profile's priorities into one.
- **Set the auto-play score per profile.** This is the total at which a link starts without waiting for the others. It stays at 10 unless you change it.
- **The player names the video range and audio,** such as "Dolby Vision · English · 5.1 · E-AC3", under the title. For plain video files this needs ffmpeg and a proxied stream, and downloads don't show it.
- A page for addresses that don't exist and pages that fail to load, with a way back to Home.

## Changed

- **Retry download** is now a button on the download's row.
- The title page shows the source with its plugin's icon, and the season picker, episode search and page range have a glass look.
- There are three source profiles to begin with instead of seven. Of profiles 4 to 7, those you never named, changed or chose are removed.

## Fixed

- A downloaded episode starts at once without internet, in the web player and mpv, instead of after up to 30 seconds. It also plays by itself with auto-play off.
- The server no longer uses a whole processor core while a player's buffer is full.
- Search, link and download updates stop as soon as the browser or app leaves. A search you leave also stops running in the plugins.
- An open Home picks up plugins installed or removed from another tab or device.

## Known limits

- Subtitle syncing has not been tested in Safari or Firefox. A DASH stream's own subtitles can't be moved.
- Choosing a download's source has not been tested in Safari on iOS or in Firefox.

## Upgrading

- **Back up the database if you may want to go back.** This version updates it when it first starts, and 1.0.0 can't open it afterwards.
- No settings need changing.
- Android 1.0.0 still works with this server, but saving priorities from it puts a changed auto-play score back to 10.
