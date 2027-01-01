# Server 1.1.4

## Added

- **Your own movies and shows** appear as a source called **Local**. Add the server's folders in Settings → Local files. Each folder can be a section on Home, and files are only read, never renamed or moved.
  - Titles get posters, descriptions, cast and episode names from TMDB. There is nothing to set up, and you can enter an API key of your own. Titles that could be several things are listed for you to pick, and any match can be changed.
  - Videos that TMDB has no picture for show a frame of the video instead. This needs ffmpeg, which the Docker image already has.
  - Renamed or moved files keep what you watched, and so do titles on a drive that is not connected.
  - History and bookmarks of these files stay on this server, and do not sync.
- **The player's episode list shows** each episode's picture, progress, length, air date and plot, one season at a time with a season picker.

## Changed

- Clicking a Home section's name opens its full list, like **View all**.
- A title's logo or name now scrolls with the backdrop and moves into the header just before it would be covered.
- **Clearing recent searches asks first.**
- The source picker's links for managing sources are smaller and quieter.

## Known limits

- A browser plays only the video formats it knows. mpv and the Android app play nearly all of them.
- Safari and Firefox have not been checked with the new pages.

## Upgrading

- **Back up your data before upgrading if you may need to go back.** This version updates the database, and 1.1.3 cannot open it afterwards.
- **Any signed-in device can add folders** inside `local.roots` and watch the videos in them. By default that is your home folder and wherever drives are mounted. Set `local.roots` in `config.toml` to narrow it.
- With Docker, mount your videos read-only, for example `-v ~/Videos:/media:ro`, or use the commented line in `docker-compose.yml`.
- When TMDB takes no key or cannot be reached, the names of your titles are sent to `db.wecollege.net`, a third party's mirror of it. You can turn lookups off in Settings → Local files.
- Update the Android app to 1.1.4 to manage local files from it.

This product uses the TMDB API but is not endorsed or certified by TMDB.
