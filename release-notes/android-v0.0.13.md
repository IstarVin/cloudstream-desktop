# Android 0.0.13

## Added

- **Update plugins automatically** switch in the plugin settings (repo mode). When it's on, the desktop installs newer plugin versions at startup and every few hours. Needs server 0.0.12 or newer.
- Finished downloads can be saved to the device: a save button on each finished download hands the file to the system download manager, which puts it in your Downloads folder. On Android 9 and older the app asks for storage access first. Not shown on Android TV.
- Multi-select on the Downloads screen, with bulk actions on the selected rows (Select, Select all, Clear selection).
- A badge on the Downloads tab shows how many downloads are running or waiting.
- Starting a download shows a **View** action that opens the Downloads screen (not on Android TV, where a remote can't reach it).
- Downloading a season explains why nothing was queued when the remaining episodes are failed or paused, and points you to Downloads to retry or resume them.

## Changed

- Downloads reconnect more reliably. The live connection to the server is dropped and reopened after 40 seconds of silence, retries back off instead of repeating every second, and a malformed update is skipped instead of ending the stream. It also stops while the app is in the background or a player is in front of it.
- When the server no longer accepts the device, Downloads says so and offers **Retry**. Before, a dropped connection could leave a stale "lost the connection" notice on return.
- Download rows and buttons only redraw when their own download changes, which makes the list smoother while many downloads run.
- Screen readers hear a download's state ("Downloading", "Paused"…) and the Downloads tab's active count.
- On Android TV, the bulk buttons keep their place in the focus order and confirmation dialogs start on the safe action.
