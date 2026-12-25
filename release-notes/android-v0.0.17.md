# Android 0.0.17

## Added

- **Search one source from Home.** A search started on Home covers only the source shown there. **Search all sources** repeats it everywhere. The Search tab still asks every source.

## Changed

- **Downloads say more.** The list shows what a download is waiting for, whether an episode is subbed or dubbed, and when a file is gone from the server, with a button to download it again.
- Downloading another source for an episode you already have asks before replacing the file.
- The button that downloads a season shows how many episodes are queued so far. Queuing and deleting go on after you leave the screen, and pausing or stopping all downloads also stops the queuing.
- Live streams can't be downloaded any more and don't resume at an old position.
- The screen may turn off while a video is paused, has ended or has failed.

## Fixed

- **"All links failed" after a long pause.** Stream addresses expire. When one does, the app looks the links up again and goes on with the same source at the same place.
- **Playback that ended when the connection dropped.** While the server can't be reached, the player waits for it and goes on with the same link.
- A host that doesn't answer is given up sooner while there are other links to try.
- The subtitle you picked, or none, and a pause carry over to the next link.
- Pausing works while a video is still loading, and a title you left while it loaded doesn't start unseen.
- A video that comes back to the screen paused shows its controls.
- Playback with the screen off no longer stalls because the device went to sleep.
- Files with `#` or `%` in their name are saved to the device under the right name.

## Notes

- Works with older servers, but the new download details need server 0.0.16.
- This version asks for one more permission, to keep the device awake during playback. Android grants it without a prompt.
