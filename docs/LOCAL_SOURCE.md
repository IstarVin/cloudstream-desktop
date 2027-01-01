# "Local": a source made of the files on the server

Status: in progress on `feat/local-source`, planned on 2027-01-01.

## Goal

Films and shows that are already on a disk appear as a source of their own, **Local**, in the source picker. The server finds them
in folders the user adds, recognises them by their file names, and gets posters and descriptions from TMDB, much as Jellyfin does.
Each folder can be a section on Home.

The storage is that of the server the app is connected to: the desktop's files with the desktop server, the phone's own with "This
device". Files are only ever read, never renamed, moved or deleted.

## Decisions

| Decision | Why |
|---|---|
| A provider built into the server, not a screen of its own | Home, search, titles, history, mpv and casting already work with any provider |
| The source shows up once there is a folder | Nobody needs an empty source |
| A folder may be inside another one; a file belongs to the nearest | So any subfolder can be a section |
| Titles have ids of their own, kept when files are renamed or moved | History, bookmarks and matches hang on them |
| An unplugged drive is "away", not empty | Or a scan without it would forget everything |
| Files are served by id, never by path | Nothing outside of the folders can be asked for |
| History and bookmarks of Local don't sync | Decided 2027-01-01. Another server doesn't have the files |
| TMDB with a default key put in at build time, and a field for one's own | Decided 2027-01-01. Without a key titles keep the names of their files |
| On a TV without a folder picker, later | Decided 2027-01-01. A TV on the desktop server has the desktop's library already |
| No transcoding | mpv and the app play nearly everything; a browser plays the formats it knows |

## Matching

- An id in a file's or folder's name (`{tmdb-603}`, `[imdbid-tt0133093]`) counts first, then the exact name and year, then the name
  within a year of it, then the year as part of the name ("Wonder Woman 1984").
- Of several with the same name, one is taken only if it has five times the votes of the next. Otherwise the title is *unsure*: it keeps
  its file's name until somebody picks an entry, and is looked up again each week.
- Titles that turn out to be the same entry are shown as one. Picking another entry for one of them splits them again.
- Anime numbered through all seasons is shown in TMDB's seasons. The episode's data keeps the file's number, so progress survives.
- What TMDB said is kept in the database. Shows that are still running are asked about weekly, new episodes without a name daily.

## Steps

1. Done: scanner, provider and playback on the desktop, by file names alone.
2. Done: TMDB. Tested against a stand-in only, so far without a real key.
3. Done: the settings page on the web, with the folder browser and fixing matches.
4. Android: the settings page on phone and TV, and the phone's storage under "This device".
5. Later: storage on a TV, `.nfo` files and pictures beside the videos, watching folders live, thumbnails for home videos.
