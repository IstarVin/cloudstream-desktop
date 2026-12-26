# Server 0.1.3

This release changes the web UI only.

## Added

- **Home and the title page take their colour from the artwork.** A soft, dark glow of the title's picture lies behind the whole page. On Home it changes with the featured title and, in browsers that support scroll-driven animations, fades out further down the shelves.

## Changed

- **The source picker starts with the types.** Its list stays empty until you choose a type, such as movies or anime, or search for something. Sources that offer no type to choose are still listed at once.
- The type buttons in the source picker are smaller, and on phones they are one row to swipe. "Reset filters" stands at the end of the line with the count whenever a filter or a search is set.
- **A wide poster is used as the backdrop** when a title has no backdrop of its own, sharp and across the whole width instead of blurred. This applies to the title page, Home and the player while it loads.
- The source selector and its list are clear glass, and so is the title page's header on phones.
- "View all" beside a shelf's scroll arrows is plain text, so it no longer looks like one of them.

## Fixed

- Marked episode rows, such as the next one, are lightly tinted with rounded corners instead of a solid dark band.
- **The subtitle preview** in Settings has a picture that goes from light to dark behind the text, so the outline and the dark box both show.
