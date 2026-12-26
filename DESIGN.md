# Cloudstream design system

The web implementation is the visual reference for both clients. Catalog browsing is artwork-led; search, library and settings prioritize scanning and predictable controls. The app uses a near-black neutral canvas and a white accent for actions, selection, focus and watch progress, so that artwork supplies the color. The look is modelled on Nuvio Mobile's current design; its values are recreated here, never its code, icons or font files.

## Shared foundations

| Role | Value | Use |
| --- | --- | --- |
| Background | `#0D0D0D` | Page canvas |
| Surface | `#1A1A1A` | TV rail, rows, text fields |
| Surface 2 | `#222222` | Fields, artwork placeholders, secondary controls |
| Surface 3 | `#303030` | Raised/interactive surfaces |
| Text | `#F5F7F8` | Titles and body copy |
| Muted | `#969CA3` | Metadata and supporting copy |
| Accent | `#F5F5F5` | Primary actions, selected states, progress |
| Accent, hovered | `#E0E0E0` | Filled controls under a pointer (web) |
| Accent ink | `#111111` | Text on filled accent controls |
| Accent soft | Accent at 15% | Selected navigation and filters |
| Glass | `#1C1C1E` at 70% over a 24-unit blur; unselected items `#C3C8CD` | The floating navigation |
| Divider | White at 10% | Subtle separation and artwork borders |
| Success / warning / error | `#66BB6A` / `#FFC857` / `#E36A8A` | Status feedback |
| Brand | `#FF8A4C` | The logo, and nothing else |

The accent is nearly the text color, so color alone never carries a state: a selection also has a soft or filled background, what needs attention uses the warning color, and a control that is on is filled (the cast button).

Source tokens live in `web/src/app.css`; Android maps them to Material roles in `android/src/main/kotlin/com/istarvin/cloudstream/ui/Theme.kt`. Keep this brand palette fixed rather than replacing it with wallpaper-derived colors. Text over artwork uses white and a dark scrim.

Use Inter (SIL Open Font License, bundled in both clients; scripts it lacks fall back to the system's fonts), with large tight page headings, semibold section headings and poster labels, and quieter metadata. The sizes are 38 for page headings (32 to 38 on the web, by viewport width), 26 for headlines, 22 for large titles, 18 for section headings, 16, 15, 14 and 13 for body text and labels, and 12 for the smallest metadata. The web has them as `--fs-*`; use those rather than raw pixels. Android uses scalable `sp`: 38/42 for page headings, 18/24 for section headings, 14/20 for poster labels, and 13/18 for supporting text, and always follows the system font size. TV retains its own larger scale. Page headings use tight negative tracking; body text has none.

Use 8-unit spacing steps with 4-unit refinements. Artwork and cards have 12-unit corners (`--radius`, `shapes.medium`); buttons, text fields and selections in the TV rail and the settings list have 16 (`--radius-control`, `shapes.control`); the floating navigation and its selection are pills, and so is the source selector, which on the web holds its search too; thumbnails and small nested items have 8. Cards of settings have 24, dialogs and sheets 28, menus 20 with 14 for their items. Avoid adding containers around every shelf: the artwork supplies the structure.

## Layout and platform translation

| Web pattern | Android adaptation |
| --- | --- |
| Page heading and short introduction | Shared `ScreenHeading`, wrapping supporting text and 48dp native action targets |
| Floating navigation at the bottom below 900px, at the top centre above | The same at the bottom below 600dp window width and at the top centre above; 96dp rail with labels below icons on TV |
| White active link on a soft white pill, light grey inactive links | Rounded Material icons in both states; the same colours and pill |
| Centered content with a 1400px maximum. Side padding (`--gutter`) 16, 24 from 768px, 28 from 1024px, 32 from 1440px | Catalog area capped at 1400dp, with the same padding by pane width (`Gutter`). Above 900dp the settings keep 20dp more, because their own padding is fixed. TV: always 20dp, and 20dp more above 900dp |
| Home opens with up to five titles from the chosen source's first shelf: backdrop, logo or name, and type, genre, length and year. A press opens the title; there are no buttons. The source selector with search beside it, below 600px a button to the search page, follows below them; from 900px both stand on the backdrop, at the end of its foot, in the navigation's glass | The same titles on touch screens, always with the source selector below them, search at its end and a search button where the field does not fit. TV has no featured titles |
| Without them, the Home heading, then the source selector with search beside it; from 900px both stand beside the heading. Below 600px the search is a button to the search page, set to this source. Plugins are managed from the end of the source picker | Expanded panes keep search beside the heading and plugin management beside the selector; compact panes follow the narrow web layout. Where the field is missing (compact panes and TV), a search button beside the selector searches the current source |
| Horizontal poster shelves with desktop arrows | Swipeable lazy rows; D-pad focus and scrolling on TV |
| "View all" at the end of a shelf's heading: a chevron in a 32px circle, with words from 600px, where it sits beside the scroll arrows | "See all", the same circle on all touch screens; on TV it is the last card of the shelf, which stops loading at about 30 titles so a remote gets to it |
| Continue-watching cards: the button on the artwork plays, the rest opens the title | The same two targets on touch screens; on TV the card opens the title, where Play has the focus |
| Artwork 126px portrait / 248px landscape; 140 / 272 from 600px; 160 / 304 from 900px | Artwork 126dp portrait / 248dp landscape on compact panes; 160dp / 304dp at 720dp pane width. TV as before: 160dp / 288dp |
| Library and collection grids | Adaptive cells, so that a phone 360dp wide has three across; 10dp between columns. TV keeps cells of at least 156dp |
| Continue-watching cards have everything on the wide picture | The same on touch screens. TV keeps the text below the picture |
| History rows: thumbnail with progress, what was watched and when, and a remove button beside it. Removing offers Undo | The same rows and Undo; TV asks first instead |
| Title page: a backdrop across the whole window with the logo on it, centered below 768px and left-aligned above; then Play and "…" | The same, left-aligned from 720dp of pane width. TV keeps its scrimmed hero with a 96dp portrait artwork, in a page of 760dp at most |
| Below 900px, a header with the logo comes in once the backdrop has scrolled away. Back and the cast button stay in the top corners at every width | The same header below 600dp. TV has neither |
| Episodes heading with a download icon beside it; below it a find field over 20 episodes and "Jump to next" over 12 | Phones show Find and Download as icons beside the heading, and Jump to next by name. TV names all three |
| Episode cards for a short season with pictures, 296px wide / 360 from 600px / 420 from 1200px; a list otherwise | The same cards, 360dp in wide panes. TV always has the list |
| Episode rows and cards with download and watched buttons | The row or card plays. Phones show one button on it and the rest behind a long press, which screen readers get as actions; TV shows both buttons beside the row |
| Downloads: Select, and one menu with what applies to all of them | The same; selecting adds a bar below the list, with its actions as icons over their names in one row, and Back ends it |
| Settings: a list of pages. Below 1080px a page has its own address and a sticky Back header; above, it sits beside the list, 720px wide at most | The same list and pages. Below 760dp of pane width a page is a screen of its own, so system and predictive Back lead to the list; above, it sits beside a 288dp list (308dp on TV). On TV the page follows the focus in the list; Right or OK goes into it and Back returns to its row |
| No web equivalent (a browser opens one server by its URL) | Server button beside the Home heading once two servers are saved: icon on phones and tablets, icon and name on TV |
| Web dialogs and source pickers | Material bottom sheets; focus-contained dialogs on TV |

Android layout decisions use available window/pane width, not device model. Title details use one scrolling column with episodes below the show information on all window sizes and TV. A title opens in the audio version last watched, on the web too, and stays in it while it is open: a mark or a play must not swap the list. Preserve predictive Back transitions, scroll restoration, touch refresh, system/keyboard insets and TV focus outlines. Do not copy web hover interactions onto touch screens.

## Component rules

- App identity uses an orange cloud silhouette with a transparent play cutout on the dark background. The canonical artwork is `web/static/favicon.svg`; run `python3 scripts/generate_icons.py` (ImageMagick required; DejaVu Sans for the TV label) to regenerate the web PNGs, Android adaptive/themed foreground and TV banner. Maskable and Apple icons use full-bleed backgrounds; Android keeps the mark within its adaptive-icon safe zone.

- A shelf's heading is 24 below what comes before it and 10 above its row. Artworks are 10 apart, start level with the heading and leave the screen at its edge rather than stop at the gutter. On Android a card has 5dp of padding around it, which carries its press area and hangs outside the gutter (`Shelf` and `CardInset`; 8dp on TV, for the focus ring).
- Poster artwork is 0.675 wide to 1 high, without a border or shadow. Its title is below it on one line with an ellipsis, then one line of muted source or year metadata, which keeps its height when empty so that a row stays level. Without a picture, the title itself stands in the middle of the artwork, in at most three lines.
- A title that is in the library has a white 20-unit circle in the artwork's top right corner: a check for the completed list, a bookmark for the others. The library page itself doesn't show it.
- A Continue-watching card shows the episode's picture, else the title's backdrop, else its poster; one that doesn't load gives way to the next. The picture melts into the page's colour from about a third of its height down, in several steps, because two leave a visible line. On it, bottom left: the show (15, or 16 from 900px), then one line with `S1 E2` in the text's colour and the episode's name, quieter; top right: the time left; along the bottom edge: the progress. The play button moves up as far as the words need. The source isn't on the card but in its accessible name.
- A history entry has the title at 15 in at most two lines, then `S1 E2` in the text's colour and the episode's name in the muted one, then at 12 the time left, when it was watched and the source. A film has no second line. A name that only repeats the number ("Episode 2") is left out here and on Continue-watching cards, and times are short on both: `1h 5m left`, `11m ago`.
- These two rules are the web's so far: Android still has the code above the show, the time left beside the episode, and longer times in its history.
- Placeholders have the size, shape and spacing of what they stand for, so that nothing moves when it arrives. They are white at 6%, and one band of light crosses all of them together every 2.4 seconds. With reduced motion (animations off on Android) it doesn't.
- The title page's backdrop is 1.33 times the width on a phone (420 to 760) and 0.45 times in a wide window (420 to 720), but never more than 72% of the window's height (60% when wide), so that Play is on the first screen. It moves at half the scroll speed (not with reduced motion) and melts into the page over its last 320 in seven steps. Without a backdrop the poster stands in: filling it on a phone; blurred, with the sharp poster beside the text, in a wide window. With no picture at all the area is 240 high.
- On the backdrop: the logo, or the title at 38/42, and up to three genres. A logo that doesn't load gives way to the title, and the title is always the page's heading for screen readers.
- Play is a white pill, 52 high. The 52 circle with "…" beside it opens further circles for the library, the download and the source's page, over 240ms. While they are closed it carries the library mark. If there is only one of them, it stands there itself.
- Episode cards have their text on the picture like the Continue-watching cards, over black: code, name, two lines of plot, then state, runtime and date, with the progress at the bottom edge. The row opens at the next episode and never moves when one is marked. Cards are for a season of at most 20 episodes with at least one picture of its own.
- TV keeps 2:3 posters with a border, two lines of title and initials where there is no picture, without library marks.
- The web title search (`SearchField.svelte`, on Home and Search) has the source selector's surface and 12-unit corners. Empty, it shows only its icon and placeholder; a clear button and a white arrow appear once there is text. Focus is a 2px white ring on the field's own edge.
- A search started from Home covers only the source shown there, on the web and Android. The Search page then names that source under the field, next to "Search all providers" ("Search all sources" on Android), which repeats the search everywhere. The Search tab itself searches every source.
- Primary actions use filled white with 16-unit corners; outlined actions share the same corners. Secondary actions, unselected tabs and supporting text stay quiet.
- Text fields use a filled surface, subtle border and 16-unit corners; focus changes the border to white. Retain native keyboard actions and remote text entry.
- Android uses the Material Rounded icon family throughout, including auto-mirrored rounded icons for directional controls. Use rounded outline glyphs where state needs a hollow counterpart (for example, `CheckCircleOutline` for unwatched episodes).
- The navigation is a pill of frosted glass floating over the page, 14 units above the bottom edge (or the system's bar there): 64 high and at most 400 wide with names under the icons. Scrolling 60 units down hides the names, and it shrinks to 48 high; 12 units back up, or another page, brings them back, over 300ms. With reduced motion on the web it changes at once.
- In a wide window it is at the top centre, 10 units from the edge, with icons alone; on the web a name shows under the pointer or the keyboard's focus. There is no sidebar, and so no logo beside the pages.
- The tint keeps names readable over a white poster, so do not lighten it. Where nothing can blur what is behind (Android before 12, older browsers) it is 92% instead.
- What scrolls passes under the pill and ends above it; what stands still (sticky headings, the save and selection bars, the now-playing bar, messages) keeps clear of it. The room it takes is `--nav-h` and `--nav-top` on the web and `LocalBarSpace` on Android. Neither changes when the pill shrinks, so that a page never moves by itself; only the now-playing bar follows it down.
- Hidden names stay available to screen readers, and every item keeps its selection semantics and a touch target of at least 48 units across.
- The TV rail stacks labels below icons and uses the play mark alone for identity, with a full-item soft white selected background and visible focus.
- Settings live on pages, never behind tabs. The list groups them by where they apply (this device, the server, the account), and each row says what its page is set to; something that needs attention is worded there in the warning or error color.
- A settings group is a muted label, one card of surface colour with 24-unit corners, whose rows are separated by a hairline that starts at their text, and an optional note below. An icon stands in a 36-unit tile with 12-unit corners, filled with the accent at 12% (the warning or error color where the row has one). TV keeps separate rows with a 2-unit gap. A row has a title, optional help and one control at its end: a switch, a value that opens a chooser, a stepper, a button or a chevron. Do not put cards inside groups. Changes save at once and say when they failed; only what is edited as a whole has a Save button (source profiles, a plugin's own settings on the web, the password).
- Failures say in plain words what didn't load and offer Try again. On Android the failure stays, with "Trying again…" on its button, until a try works; on the web the loading state stands in meanwhile. In settings one press asks again for everything that failed, not only for the part it is on. The raw message stays behind Details.
- A question before something is lost names it in its title and has Cancel first and the destructive answer last, in red (`ConfirmDialog` on both clients).
- Dialogs are at most 460 wide. Their answers are filled buttons side by side and equally wide, stacked in the same order when a label doesn't fit. Tall content scrolls between title and answers.
- Sheets float 10 units from the window's edges, at most 560 wide, with a small handle. Their rows are at least 56 high; the chosen one has the accent at 8% and a check. Menus are `#222222` and mark the chosen item the same way.
- Sheets, dialogs and menus have a line inside their edge that catches light from above: white at 16% at the top, 4% at the bottom. TV keeps plain dialogs without it.
- Player controls are white icons without a circle behind them, over two scrims: black at 70% above and 80% below, with the picture between them left as it is. The title and the time stand just above the timeline. What the player waits for takes the line under the title while the controls show, and the middle of the picture while they don't.
- The timeline has no thumb: a pill 6 high that grows to 10 while it is held, in an area 48 high. A keyboard's focus shows as a ring around it. Marks for what can be skipped lie under the played part, so that the position always shows.
- Until an episode's first picture, its backdrop stands there with the logo slowly growing and shrinking, which episode it is and what the player waits for. The middle buttons, the title and the timeline stay away meanwhile.
- "Skip" stands at the bottom left with a line that runs out over 10 seconds; after that it comes back with the controls. "Up next" is a card at the bottom right, and previous and next leave while it shows.
- In low windows (under 480 high, and on the web under 600 when they are at least 568 wide) nothing in the player may cover anything else: the middle buttons stand between the top row and the timeline, move beside a card, and cards get smaller.
- Player panels are solid surfaces over a dimmed picture, so that their text stays readable whatever is playing. They have the shape, rows and marks of sheets.
- Snackbars and toasts use a raised dark surface. Android snackbars offer Undo for removals; on TV, where a remote can't reach them, a dialog asks first and opens on the safe button.
- TV focus is a 3dp white ring with a dark line inside, drawn within the control's bounds; on filled white controls the dark line is thicker, because it is what shows there. An action never sits inside something clickable: a remote can't reach it, so a row's main part and its actions are separate targets next to each other. Nothing that can take the focus surrounds a control, the video behind the player's prompts included: before Android 16 the first Back would only move the focus out to it. Entering a row of chips or tabs lands on the selected one. A screen that opens focuses its main action, and one that is returned to focuses the item that was opened. When what has the focus goes away, the focus stays in that part of the screen instead of jumping to the rail. A control that is busy keeps the focus and ignores presses, because disabling it would drop the focus.
- Headings wrap with system font scaling. Names under icons in a bar of equal parts grow to 1.15× at most (selection actions, TV rail) or 1.1× (the floating navigation), because a larger one would be cut off. Controls retain Android's minimum touch targets and built-in accessibility semantics.
- Preserve factual copy and real catalog imagery. Featured titles on Home are real titles from the chosen source, in its order; do not invent, promote or decorate any.
- The featured titles must not cost the page anything. They ask for details only once the shelves are on their way, two at a time, and stop when the source changes. Their place is held from the start, except for sources known to have no backdrops, and is given up after 6 seconds; nothing appears later that would push the page down. From 900px on the web they show the top of the picture, where the faces are, and are up to 80px taller than elsewhere, for the source row they carry, but only up to 60% of the window's height. They change every 8 seconds and stand still with reduced motion, under the pointer, with the focus, out of view and after the viewer has turned one.

## Verification

Compare live web and Android renders with the same catalog. Check phone, wide/tablet and TV layouts, a 1.3 font scale, title details, library grids, settings, source pickers and empty/error states. Run the Android build, unit tests, lint and the existing TV navigation/focus and refresh instrumentation tests after changes to shared components.
