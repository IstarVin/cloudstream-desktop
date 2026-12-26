# Server 0.0.17

The web UI has a new look, modelled on Nuvio Mobile: near-black surfaces, a white accent and the Inter typeface.

## Added

- **Featured titles on Home.** Up to five titles from the chosen source's first shelf stand at the top with their backdrop, or their poster when there is none. Press one to open it.
- **Wide pictures in Continue watching.** The server now saves the title's backdrop and the episode's picture when something is played.
- **A loading screen in the web player** with the episode's backdrop, the title's logo and what the player is waiting for.
- **Episode cards** with picture, plot and progress, for seasons of up to 20 episodes that have pictures. Longer seasons keep the list.

## Changed

- **Navigation floats.** A glass bar replaces the bottom bar and the sidebar. In small windows it is at the bottom and hides its names while you scroll down; in wide ones it is at the top.
- **Home** has the source selector and the search in one control. Plugins are managed from the end of the source picker.
- **Continue watching and the history** show the title first, then the episode, with shorter times.
- **The title page** has a tall backdrop with the logo on it. The library lists, a film's download and the source's page are behind **…** beside Play.
- **Downloads** has one card per title. A title with several downloads opens to show them, and says how many there are, their size and whether a file is gone. What applies to all unfinished downloads is in one menu.
- **The web player** has plain icons and a timeline without a thumb.
- Settings, sheets, dialogs and menus have the new look as well.

## Fixed

- **Sites left unusable for minutes after a Cloudflare check.** When Chromium had the site's page in its cache, the check could give up with "Not attached to an active page".

## Notes

- The database is upgraded on the first start, and older servers can't open it afterwards. Back up the data folder first if you may want to go back to 0.0.16.
- Titles you played before this version show their poster in Continue watching until you play them again.
- The new look has not been tested in Safari or Firefox yet.
