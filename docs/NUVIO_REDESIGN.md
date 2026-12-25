# Nuvio-style redesign

The web UI and the Android phone and tablet app are being restyled after [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile), one step at a time. This file holds the plan, what has been decided, and the measurements for the steps still to do. [DESIGN.md](../DESIGN.md) describes the design as it is now; update it in every step.

Work happens on the branch `design/nuvio-foundations`.

## Status

| # | Step | Result | Main files | State |
|---|---|---|---|---|
| 1 | Foundations | Colors, Inter, type sizes and corners as shared values | `Theme.kt`, `app.css` | Done, `531039d` |
| 2 | Navigation | Floating frosted pill on phones, names hide on scroll; top-center pill on wide screens | `FloatingBar.kt`, `MainActivity.kt`, `+layout.svelte` | Done, `a31f773` |
| 3 | Shelves and cards | Nuvio's poster sizes and spacing; Continue watching text over the image | `Components.kt`, `HomeScreen.kt`, `Poster.svelte`, `HomeShelf.svelte` | Next |
| 4 | Title page | Tall backdrop, centered logo, white Play pill, "…" button that fans out, episode cards | `TitleScreen.kt`, `title/+page.svelte`, `EpisodeBrowser.svelte` | |
| 5 | Settings, sheets, dialogs | 24-unit cards, icon tiles, floating sheets | `SettingsRows.kt`, `settings/ui/*` | |
| 6 | Player | Bare icons, timeline without a thumb | `PlayerScreen.kt`, `WebPlayer.svelte`, `SeekBar.svelte` | |
| 7 | Home hero | Up to 5 rotating titles from the first shelf | Home on both clients | |

Android TV comes after these, once the separate NuvioTV project has been looked at.

Each step ends with the checks under [Finishing a step](#finishing-a-step) and screenshots to review, before the next one starts.

## Decisions

- **Which Nuvio:** its current code (read at 1.1.0-beta.11), not the Play Store screenshots, which show an older design.
- **Copy the look, not the work.** Nuvio is GPL-3.0 and this repository has no license, so recreate values in our own code. Never copy its code, icons or font files. Its JetBrains Sans says "All rights reserved"; we use Inter.
- **Accent:** white. The logo, the app icon and the browser extension stay orange.
- **Attention:** yellow (`#FFC857`), because a white accent can't say it.
- **TV:** shares the colors and keeps its own layout, type sizes and focus rules, including the side rail.
- **Text size:** follows the phone's setting. Nuvio locks it.
- **Kept from this app:** source selector, Downloads tab, cast button, Undo, predictive Back.
- **Left out:** glass refraction, the jelly drag of the navigation, the ash effect when something is removed, and Nuvio's extra themes.
- **Glass:** 70% tint where Nuvio has 55%, with lighter names, so that they stay readable over a bright poster.
- **Wide windows:** no sidebar, and so no logo beside the pages.
- **Now-playing bar on Android:** stays behind the keyboard while typing, which leaves more room for search results. It used to stay above it, and can again if that is missed.

## Remaining steps

Sizes are Nuvio's, in dp (px on the web), and type is size/line height. They were read from its source and not measured on a screen, so judge the result by eye.

### 3. Shelves and cards

**Posters**
- 126 wide with a 0.675 ratio (about 126 × 187), 12 corners, 10 apart, no border or shadow. Ours are 140 wide on phones, and that includes the card's own 8 of padding on each side.
- 6 below: title 14/20 on one line, then the date in muted small text. No image: the title centered, 3 lines, 14 padding.
- Badge: 20 circle, 6 from the top right corner; a check for watched, a bookmark for in the library.

**Shelves**
- Side padding 16; 24 from 768, 28 from 1024, 32 from 1440. Heading 18/24 semibold, 10 above its row, about 24 between sections.
- "View all" is a 32 square with a chevron and 16 corners.

**Continue watching**
- About 247 × 140, 12 corners. The scrim is in the background color: clear to 45% of the height, 70% at 60%, 95% at the bottom.
- Bottom left, 10 padding, 2 apart: `S1 E2` at 10, show title at 14 semibold, episode title at 10.
- Top right, 7 in: a badge with 4 corners, such as "19m left" or "Up next".
- Progress: 3 high, rounded, 9 from the sides and 4 from the bottom, on black at 30%.

**Loading:** skeletons shaped like the real cards, white at 6% with a 10% band sweeping across every 2.4s, all in step.

**What to watch for**
- Saved entries (`ContinueEntry`, `HistoryEntry`, `Bookmark`) keep only a poster, which a wide card would crop. Save the backdrop and the episode's image on the server too. Older entries keep the poster until they are played again.
- Skeleton widths must match the cards. TV has no Play button on these cards and needs room for its focus ring.
- Tests nearby: `HomeRefreshTest`, `SectionNavigationTest`, `SearchSourceTest`.

### 4. Title page

**Backdrop on a phone**
- 1.33 × the width, between 420 and 760 high, moving at half the scroll speed.
- It melts into the background over its last 320: 0% at the top, 4% at .16, 14% at .32, 34% at .50, 62% at .68, 84% at .84, 100% at the end.
- Centered at the bottom: the logo (60% of the width, 80 high) or the title at 38/42, then up to three genres separated by dots.
- Scrolled past it, a solid 56 header with the logo slides in (150ms in, 100ms out).

**Actions**
- Play is a white pill, 52 high. Beside it, 12 away, a 52 circle with "…" that turns and opens further circles to its left over 240ms.

**Details**
- Year and runtime in 16 bold, an outlined age badge, the rating; then the plot at 14/22 in three lines with "Show more".
- Cast: 80 circles, 16 apart, with name 14 and role 12.

**Episodes**
- Side-scrolling cards, 296 × 184 on a phone up to 420 × 256, 12 corners, a 1-unit white line at 12%.
- Text over a black scrim: code badge, title in bold, two lines of plot, then runtime and date. Progress is 4 high inside the padding.
- Use these for short seasons only. Long ones keep the list, with Find and "Jump to next".

**What to watch for**
- Not every plugin supplies a backdrop or a logo, and offline there is neither: each needs a fallback.
- The top pill floats over the backdrop on wide windows, and scrolling to an episode must stop below it.
- On TV, focus on the actions scrolls to the top of the page. Tests nearby: `TitleVersionTest`, `TvAppTest`.
- Trailers are already in the data (`trailers`), but neither client shows them. They are not part of this step.

### 5. Settings, sheets and dialogs

- **Groups:** one surface with 24 corners and hairlines inset to the text, instead of our separate rows with a 2 gap.
- **Rows:** 16 × 14 padding, a 36 icon tile with 12 corners filled with the accent at 12%, 14 to the text, title 15 and description 14 muted.
- **Dialogs:** at most 460 wide, 28 corners, 20 padding. Buttons side by side with 16 corners, at least 48 high, stacked when their labels don't fit.
- **Sheets:** float 10 from every edge with 28 corners, a 36 × 4 handle, and black at 56% behind.
- **Sheet rows:** at least 56 high, 12 corners; selected is the accent at 8%.
- **Menus:** at least 180 wide, 20 corners, `#222222`.
- **Edge:** sheets, dialogs and menus have a 1-unit line, white at 16% on top fading to 4%.

**What to watch for:** each row keeps saying what its page is set to. A question keeps Cancel first and the destructive answer last. On TV sheets are dialogs that hold the focus. Tests nearby: `SettingsTest`, `AuthFlowTest`, `AppUpdatesTest`, `TvAppTest`.

### 6. Player

- **Scrims:** black, 70% over the top 160 and 80% over the bottom 260. The picture between them stays undimmed.
- **Controls:** white icons without a filled circle, in 48 targets. Play is 34 on a phone up to 44 on a large screen.
- **Title:** above the timeline instead of at the top; 18 on a phone, 28 at most, with the episode at 14.
- **Timeline:** no thumb. A 6 high pill that grows to 10 while touched (140ms in, 180ms out), in a 48 touch area. Track white at 30%, buffered 35% of the accent, played in the accent.
- **Time:** `12:34 / 45:00`; a tap switches to the time left.
- **Loading:** the backdrop with the logo growing from 1.00 to 1.04 and back over 2s.
- **Skip button:** bottom left, 16 corners, filled with the accent while the controls are hidden, with a bar that runs out over 10s.
- **Up next card:** bottom right, at most 292 wide, 16 corners, `#191919` at 89%.

**What to watch for**
- Keep our gestures, move-to-device, lock and quality controls, and the solid panels, whose text has to stay readable.
- The timeline needs a visible focus state for the keyboard and the remote, because the thumb showed it.
- The largest step. Tests nearby: `TvPlayerTest`, `PlayerViewportTest`, `SubtitleRenderingTest`.

### 7. Home hero

- **Height on a phone:** 82% of the screen, between 360 and 760, and low enough that Continue watching shows below it. From 600 wide: 0.58 × the width (320 to 380); from 840: 0.46 × (340 to 420); from 1200: 0.42 × (360 to 440). Bottom corners 28.
- **Content:** logo or title, then type, genre, runtime and date; centered on a phone, left-aligned when wide. No buttons: tapping it opens the title.
- **Pages:** changes every 8s with a crossfade. The dots are 8, and the open one stretches to 32.
- **Scroll:** the picture moves at 0.3 × the scroll.

**Data:** shelf items have no backdrop, logo or genres. Load the details of at most 5 titles from the first shelf. The server keeps loaded details for 10 minutes, so no new cache is needed. Skip titles without a backdrop, and leave the hero out when none has one.

**What to watch for**
- `DESIGN.md` forbids decorative heroes and invented featured titles. Change the rule in this step: the hero shows only real titles from the chosen source.
- Loading details asks the plugins' sites, so it must not hold up or fail the shelves.
- It must stop moving with reduced motion, while it has the focus and while it is off screen.

## Finishing a step

Run what `CLAUDE.md` lists: the web checks and tests, the Android build, lint and unit tests, and the instrumented tests on a disposable emulator.

Two instrumented tests failed before the redesign began and still do: `AppUpdatesTest.changelogOpensOlderVersions` and `TvAppTest.settingsShowEachPageBesideTheListAndBackRetracesTheSteps`. `StreamPlaybackTest` is skipped unless it is given a stream.

Look at both clients with the same catalog:
- Web at 320, 390, 960 (settings still open as one page) and 1440.
- Android on a phone, on its side, on a tablet and at 1.3 font scale, with gesture and with three-button navigation, and with the keyboard open.
- Page ends, messages and the now-playing bar stay clear of the navigation (`--nav-h` and `--nav-top` on the web, `LocalBarSpace` on Android).
- TV looks and behaves as before.

Chromium's device emulation at 2× shows sharp text through blurred glass. A real window doesn't, so check blur there.

**Not yet checked for steps 1 and 2:** Safari, Firefox, a real phone, and the TV screens by eye.
