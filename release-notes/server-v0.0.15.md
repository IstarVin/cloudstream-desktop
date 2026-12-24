# Server 0.0.15

## Added

- **Undo when removing from history** in the web UI. The entry comes back with its watch progress if you undo.
- **Requests through the browser.** Some Cloudflare sites let only a real browser in. The server now sends those requests through Chromium, so plugins that need such sites can load from them. Answers over 32 MB are not passed through.

## Changed

- **Web settings are a list of pages** instead of tabs, grouped by what they apply to: this browser, the server or your sign-in. Each row shows what its page is set to. Bookmarks to the old tabs still open the right page.
- **Titles open in the version you watched last**, subbed or dubbed. Before, a title with both always opened on Subbed. Play in the browser extension follows the same rule, without an extension update.
- Home, Search, titles, Library, Downloads and the player's panels have a refreshed look in the web UI. Types, audio tracks and streams have plain names, and the search box has a clear button.
- When something doesn't load, the web UI says what went wrong and offers to try again. An empty Home says what is missing.
- "Download all" always asks first and says how many episodes it will download.

## Fixed

- **Cloudflare checks that were solved again on every request.** The passed check was lost once a site set a cookie of its own (seen on filecrypt.cc).
- **Cloudflare checks that never passed.** This covers sites that let the browser in without issuing a clearance (seen on ouo.io), checks behind a redirect to another domain, and the compact checkbox, which the automatic click missed.
- **Long waits on failed checks.** A site that blocks the browser fails at once. After a failed check the server leaves the site alone for 2 to 8 minutes, and a server without a display no longer waits for someone to solve the check by hand.
- Streams inside a player embedded from another site are found by plugins that look for them with the browser.
- The question before deleting several downloads named only the first title.

## Notes

- In Docker, the server now warns when its timezone is UTC, also when that comes from the default in `docker-compose.yml`. Some Cloudflare checks fail when the timezone doesn't match your IP address, so set `TZ` to your own.
- Some web settings have moved. Casting is under **General**, stream proxying is under **Desktop player**, and passwords and device approval are under **Devices and sign-in**.
