# Android 0.0.14

## Added

- **Audio starts in the title's original language** when a stream has several tracks: Japanese for anime, Chinese rather than a Hindi dub, and English when you picked the dubbed version of an episode. A track you choose yourself is kept for that title's other episodes and sources.
- **The stream's own English subtitles are shown automatically.** They are timed to the file being played, so they replace a separate subtitle the player had picked. Dubbed episodes only get a forced (signs and songs) track. Subtitles you chose or turned off stay that way.

## Fixed

- Switching sources no longer blames the new source for the old one. An error from the stream being replaced could mark the new link as failed, and that stream ending could start the next-episode countdown. Picking another source or episode while a switch is still loading now cancels the earlier one.
- The "View" message after starting a download goes away on its own. It used to stay until tapped and hold back later messages.
- Deleting several downloads can be retried after some of them fail. It used to stop at the ones already deleted.
- Finished downloads with long names keep their file extension when saved to the device, and long names in scripts like Japanese no longer exceed the file name limit.
