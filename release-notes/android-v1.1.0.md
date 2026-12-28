# Android 1.1.0

## Added

- **Sync subtitles by ear.** Press **Sync** beside the subtitles, then pick the line you hear and it starts now. Buttons move all lines by 0.1 or 1 second. Each subtitle keeps its own delay until the episode changes.
- **Choose the source of a download.** Hold a download button to pick the source to download from. A film's button also offers it in a menu, and so do an episode's options.
- **Make your own source profiles.** Add up to 20, delete down to one, or copy another profile's priorities into one.
- **Set the auto-play score per profile.** This is the total at which a link starts without waiting for the others. It stays at 10 unless you change it.
- **The player names the video range and audio,** such as "Dolby Vision · English · 5.1 · E-AC3", under the title.

## Changed

- With background playback on, only the sound is decoded while the player is out of sight, which saves battery.
- The screen may sleep while the player waits for you to pick a source, or for a server it can't reach.
- **Retry download** is now a button on the download's row.
- The title page shows the source with its plugin's icon, and the season picker, episode search and page range have a glass look.
- There are three source profiles to begin with instead of seven. Of profiles 4 to 7, those you never named, changed or chose are removed.

## Fixed

- **Playback on This device uses far less processor** (in one test on a phone, about 40% of a core where it had used 130% to 230%).
- The video buffer is sized to the memory your device allows the app, so phones and TVs with little memory have fewer pauses to free it.
- A downloaded episode starts at once without a connection, instead of after up to 30 seconds. It also plays by itself with auto-play off.
- Subtitle lines shown at the same time no longer lie on top of one another.
- Subtitles move up only as far as needed when the player's controls show.
- Home picks up plugins installed or removed elsewhere in its source list.
- Pulling to refresh, or the TV's refresh button, also reloads the large title at the top of Home.

## Known limits

- Subtitle syncing and choosing a download's source have not been tested on a real phone or TV.

## Notes

- Needs Android 8.0 or newer, as before.
- **With a server, update it to 1.1.0** to add or delete profiles, change the auto-play score, or have the server's downloads start without waiting. This device needs nothing else.
