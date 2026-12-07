# Android 0.0.9

## Added

- Share a title's page link from a browser or any other app to Cloudstream and it opens that title's detail page. The link's site is matched against your installed providers by host (a `www.` prefix or a subdomain still matches, and when two providers share a site the most recently installed one is used). If no provider matches, or the link can't be opened, a message says so.
- A link shared while the app isn't signed in yet is opened once you've signed in.

## Changed

- Dragging the player's seek bar no longer pauses playback while you scrub.
