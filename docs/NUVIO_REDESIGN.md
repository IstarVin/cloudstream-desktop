# Nuvio-style redesign

The web UI and the Android app, on phones, tablets and TV, are being restyled after [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile), one step at a time. This file holds the plan and what has been decided. [DESIGN.md](../DESIGN.md) describes the design as it is now; update it in every step.

Work happens on the branch `design/nuvio-foundations`.

## Status

| # | Step | Result | Main files | State |
|---|---|---|---|---|
| 1 | Foundations | Colors, Inter, type sizes and corners as shared values | `Theme.kt`, `app.css` | Done, `531039d` |
| 2 | Navigation | Floating frosted pill on phones, names hide on scroll; top-center pill on wide screens | `FloatingBar.kt`, `MainActivity.kt`, `+layout.svelte` | Done, `a31f773` |
| 3 | Shelves and cards | Nuvio's poster sizes and spacing; Continue watching text over the image | `Components.kt`, `HomeScreen.kt`, `Poster.svelte`, `HomeShelf.svelte` | Done, `b784b9d` |
| 4 | Title page | Tall backdrop, centered logo, white Play pill, "…" button that fans out, episode cards | `TitleScreen.kt`, `title/+page.svelte`, `EpisodeBrowser.svelte` | Done, `315b37d` |
| 5 | Settings, sheets, dialogs | 24-unit cards, icon tiles, floating sheets | `SettingsRows.kt`, `settings/ui/*` | Done, `d6d5125` |
| 6 | Player | Bare icons, timeline without a thumb | `PlayerScreen.kt`, `WebPlayer.svelte`, `SeekBar.svelte` | Done, `c8f7078` |
| 7 | Home hero | Up to 5 rotating titles from the first shelf | `HomeHero.kt`, `HomeScreen.kt`, `HomeHero.svelte`, `+page.svelte` | Done |
| 8 | Android TV | Steps 2 to 7 for a remote: glass rail, hero, new cards, title page, settings, player | `TvRail.kt`, `HomeHero.kt`, `TitleActions.kt`, `EpisodeCard.kt`, `PlayerControls.kt` | Done |

Each step ends with the checks under [Finishing a step](#finishing-a-step) and its own commit.

## Decisions

- **Which Nuvio:** its current code (read at 1.1.0-beta.11), not the Play Store screenshots, which show an older design.
- **Copy the look, not the work.** Nuvio is GPL-3.0 and this repository has no license, so recreate values in our own code. Never copy its code, icons or font files. Its JetBrains Sans says "All rights reserved"; we use Inter.
- **Accent:** white. The logo, the app icon and the browser extension stay orange.
- **Attention:** yellow (`#FFC857`), because a white accent can't say it.
- **TV:** has the same look, from the same code wherever a remote doesn't need something else, and keeps its larger type and its focus rules. The layout is ours: the separate NuvioTV app was not looked at.
- **TV navigation:** the floating pill stood on its end at the left edge, where a remote gets to it from every row. It shows names only while it is used, and is not blurred, because many TVs would drop frames.
- **TV starts in the page,** not on the rail, and Right from the rail goes back to where the remote was.
- **TV hero:** one target. Dots and buttons on it would each be a stop on the way down to the shelves.
- **TV title page:** buttons with names instead of "…", which would cost a remote two more presses. The source's page isn't offered, because TVs rarely have a browser.
- **TV episode cards:** OK plays and holding OK opens the options, since a card can't have buttons of its own.
- **TV plugin management:** is at the end of the source picker, as on phones, and no longer a button on Home.
- **Text size:** follows the phone's setting. Nuvio locks it.
- **Kept from this app:** source selector, Downloads tab, cast button, Undo, predictive Back.
- **Left out:** glass refraction, the jelly drag of the navigation, the ash effect when something is removed, and Nuvio's extra themes.
- **Glass:** 70% tint where Nuvio has 55%, with lighter names, so that they stay readable over a bright poster.
- **Wide windows:** no sidebar, and so no logo beside the pages.
- **Continue watching:** Nuvio's card look, with our two targets: the button plays, the rest opens the title. After a finished episode the next one is shown as "Up next", which the server looks up at the source and keeps.
- **Pictures for wide cards:** the server saves the backdrop and the episode's picture when something is played. Titles played before that keep the poster until they are opened and played again.
- **Title page in a wide window:** the picture still spans the window, with the text on its left. Nuvio's measurements only cover phones, so this layout is ours.
- **Behind "…":** the library lists, the download of a film and the source's page. On a phone the circles open to the left and Play makes room; in a wide window they open to the right, so that nothing moves.
- **Episode cards:** for a season of up to 20 episodes where at least one has a picture of its own. Everything else keeps the list, because cards without pictures tell nothing apart.
- **Answers in a dialog:** filled buttons side by side instead of bare words, with Cancel first and the destructive answer last, as before.
- **While an episode loads:** the player shows only the way out, the bottom buttons and the title's logo, because the middle buttons would cover the logo.
- **Player panels:** float like sheets, but stay beside the picture in a wide window.
- **Now-playing bar on Android:** stays behind the keyboard while typing, which leaves more room for search results. It used to stay above it, and can again if that is missed.

- **Home hero:** stands above the source selector and takes the place of the "Home" heading, which a screen reader still finds. Its bottom corners are square, where Nuvio rounds them, because the edge of the picture showed there as a bright line.
- **Source row on wide windows:** from 900px both clients put the source selector and its search on the hero, because they decide what the hero shows and not what Continue watching does.
- **Which title leads:** the first of the shelf. If a later one is ready before it, that one waits 0.6 seconds.
- **Titles without a backdrop:** show their poster on the hero, as on the title page, because most sources have no backdrops and would otherwise never have a hero.
- **Sources without any pictures:** are remembered on the device, so that their Home opens without an empty place. They are asked again each time, in case they have some by now.
- **A hero that fails or takes too long:** goes away without a message, and the shelves never wait for it.

## Finishing a step

Run what `CLAUDE.md` lists: the web checks and tests, the Android build, lint and unit tests, and the instrumented tests on a disposable emulator.

Two instrumented tests failed on an upright phone emulator before the redesign began and still do: `AppUpdatesTest.changelogOpensOlderVersions` and `TvAppTest.settingsShowEachPageBesideTheListAndBackRetracesTheSteps`. Both pass on a TV image. `StreamPlaybackTest` is skipped unless it is given a stream.

Look at both clients with the same catalog:
- Web at 320, 390, 960 (settings still open as one page) and 1440.
- Android on a phone, on its side, on a tablet and at 1.3 font scale, with gesture and with three-button navigation, and with the keyboard open.
- Page ends, messages and the now-playing bar stay clear of the navigation (`--nav-h` and `--nav-top` on the web, `LocalBarSpace` on Android).
- TV with the remote's keys alone: into the rail and back, the hero, a short and a long season, the settings, and the player from loading to "Up next".

Chromium's device emulation at 2× shows sharp text through blurred glass. A real window doesn't, so check blur there.

**Not yet checked for any step:** Safari, Firefox, a real phone and a real TV.
