# Source priority profiles

Settings → Source priority and the Sources sheet, in the web UI and in the Android and TV app, offer named
profiles to pick and edit. There are three to begin with, and people add their own (up to 20) or delete the ones they
don't need, down to one. A profile can take over everything but the name from another one; that is an edit like any
other, so it can be undone and counts once it is saved. The active profile is saved on the
server and applies to every client, auto-play, fallback, subsequent episodes and mpv's source picker. Switching
profiles reorders the choices without interrupting a playing stream. Desktop uses an explicit active profile;
Android's Wi-Fi, mobile-data and download assignments do not apply to desktop playback.

A link's priority is its source score (default **1**) plus its nearest quality score. Defaults match Cloudstream:
Auto/unknown 4, 144p 0, 240p 2, 360p 3, 480p 4, 720p 5, 1080p 6, 1440p 7, 2160p 8. Source names match exactly.
Optional per-profile **keyword priorities** add a score once for each keyword found (case-insensitively, after trimming)
in a link's name or source, so links from the same source can be told apart: `x265` +5 and `REMUX` -5 make a 0.96 GB
x265 link outrank an 8 GB REMUX one. Keywords count toward the total priority (including the auto-play threshold and
negative-priority hiding) and apply to playback and to downloads, which rank links with the download profile. A profile
holds at most 50 keywords.
The nearest quality uses enum order for equal distances, with Auto/unknown first. Unsupported streams remain
unplayable regardless of priority. Quality, source success history, then arrival order break equal-priority ties.

With auto-play enabled, a playable link whose total priority reaches the profile's **auto-play score** (default
**10**) bypasses the usual link-count/timeout wait. Resolution continues to collect other links and subtitles. Otherwise the existing wait settings apply.
Optional per-profile filters hide links that failed during this playback session or have negative total priority.
Hidden negative links are excluded from automatic selection. The current stream always remains visible, and
manual selection remains available. Failed links are never retried automatically within a session.

## Settings API

The existing authenticated `GET /api/settings` and `PUT /api/settings` include:

- `source_profile`: the id of one of the profiles, default 1. `download_source_profile` is the same for downloads.
- `source_profiles`: an array of 1 to 20 profiles, each with an id of its own from 1 up. Clients give a new one the
  highest id plus one.

A patch without the profile that `source_profile` or `download_source_profile` names moves that choice to the first
profile left. A patch can add a profile and choose it at once. Databases from when there were always seven lose those
of the last four that were never named, changed or chosen.

Each profile has `id`, `name`, `sourcePriorities` (source-name → integer), `qualityPriorities` (quality-number string →
integer), `keywordPriorities` (keyword → integer, optional, default empty), `hideFailedSources`, `hideNegativeSources` and
`autoPlayPriority` (integer, optional, default 10; left out of answers at 10, because servers from before it refuse
profiles that have it). Missing maps default to empty; missing booleans default to
false. Omitted scores use the defaults above. Names must contain 1–80 non-whitespace characters after trimming;
source labels must be nonblank and at most 200 characters; scores must be integers from -1000 to 1000. Quality
keys must be one of 400, 144, 240, 360, 480, 720, 1080, 1440 or 2160. Invalid patches return 400 before any keys
are changed. Partial settings updates remain supported; editing profiles replaces the complete array.

Example selection: `PUT /api/settings` with `{"source_profile":2}`. Both operations return the full settings object.
Profiles persist in the existing SQLite settings table, including across server restarts. Link SSE payloads stay
unchanged; clients compute scores from the settings so profile changes also reorder links already received.
