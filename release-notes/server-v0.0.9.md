# Server 0.0.9

## Added

- Source profiles can score keywords, such as `x265` +5 or `REMUX` -5, so links from the same source can be told apart. A keyword is added once when a link's name or source contains it, ignoring case (up to 50 per profile). Keywords count toward auto-play, negative-priority hiding and the priority shown in mpv's source picker, and apply to downloads through the Download profile. The `keywordPriorities` field is optional in `source_profiles`; see `docs/SOURCE_PROFILES.md`.
- Downloads: new `POST /api/downloads/bulk` applies pause, resume, retry, cancel or clear to many downloads at once, skipping rows the action doesn't apply to and hidden rows. The Downloads page has matching "all" controls.
- Downloads page: "Delete all" on a title with several finished downloads, with the choice to keep or delete the files.
