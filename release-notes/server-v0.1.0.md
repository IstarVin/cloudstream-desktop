# Server 0.1.0

## Added

- **Continue watching goes on to the next episode.** Once you finish an episode, the title shows the one after it, marked "Up next", in the next season too. The server asks the source in the background, so a slow site doesn't hold up Home, and looks again later for a show that has no next episode yet.
- **A "What plays first" table** under Source priority shows the total of each source with each quality, unsaved changes included, and marks the ones that start auto-play at once.

## Changed

- **Source priority has no edit mode.** Every number can be changed right away, and the save bar appears with the first change. The profile can't be switched while changes are unsaved. One field finds a source or adds it, and sources without a number of their own are folded into one row. A row keeps its place while you step its number. The sources sheet has the same editor, without the table.
- **The page for approving a device** is one centred column with a six-box code field, clearer request cards and a result that stays until you dismiss it.
- **The source picker** has Manage plugins as a row of the list, and its search field is a filled pill.

## Fixed

- A few seconds of an episode opened by mistake no longer hide the title from Continue watching.
- The web player's volume slider reaches the end of its track.

## Notes

- The database is upgraded on the first start, and older servers can't open it afterwards. Back up the data folder first if you may want to go back to 0.0.17.
- "Up next" in the Android app needs Android 0.1.0.
