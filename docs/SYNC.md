# Sync between servers

Status: planned 2026-12-30. Everything is built and the hub is deployed (2026-12-30), but the servers and the app with sync are not released yet.

## Goal

Servers that are connected to the same hub share what was watched, the library, plugin repos, plugins with their settings, and
source profiles. The hub is the Cloudflare Worker that already does [sign-in](authentication.md), in [`hub/`](../hub/README.md)
(before: `auth-worker/`). A server needs its URL and an API key.

"This device" in the Android app is a server too ([ON-DEVICE.md](ON-DEVICE.md)), and syncs like the others.

## Decisions

| Decision | Why |
|---|---|
| Sync and sign-in are separate, with the same URL and key | Using the hub for sign-in signs every device out and needs the hub to be reachable. Sync alone needs neither |
| One API key per server, made and removed in the portal | A key that can add repos and plugins can run code on every connected server, so one has to be revocable without changing the rest |
| `SERVER_SECRET` stays good for sign-in, never for sync | Servers set up with it keep working |
| The folder is renamed, the deployed Worker isn't | It stays `cloudstream-auth`. Another name is another Worker, with a new URL and an empty account |
| All servers are equal once they have joined | A main server only says what the hub starts with. If it stayed the authority, what was watched elsewhere would be lost |
| Joining asks: use the hub's data, or merge | "Use the hub's data" is preselected when the hub has any. Connect the main server first |
| No end-to-end encryption | It is the owner's own Cloudflare account, and encryption means a second secret on every server. Plugin settings can hold logins, so each server has a switch to leave them out |
| The hub knows nothing about what it stores | One rule, "the newest wins", for every item. What a kind of item means is decided in `:core` alone |

## What syncs

Each row is a kind of item. An item has a key, a value, the time it was changed, and whether it was deleted.

| Kind | Key | Notes |
|---|---|---|
| `history` | provider, url | A deletion also deletes the title's progress up to that time, as `Store.deleteHistory` does |
| `position` | provider, episode data | Position, duration, label, picture |
| `watched` | provider, episode data | Separate from `position`, see [below](#watched-marks) |
| `bookmark` | provider, url | The library |
| `repo` | URL | With its place in the list: that decides which provider keeps its bare name when two repos have the same one. Repos on a local address stay on their server, and so does one from `config.toml` as long as no plugin is on from it: every container comes with that |
| `plugin` | plugin id | That it is on; turned off, it is deleted. Not one from a repo that isn't shared. Each server downloads and updates its own copy; versions and rollbacks aren't synced |
| `plugin-setting` | preference file, key | See [below](#plugin-settings) |
| `profiles` | one item | The whole list: profile ids are plain numbers, so two servers can give the same one to different profiles. Not while it is as it was in the beginning |
| `setting` | name | `autoplay_best`, `autoplay_next`, `skip_segments`, `auto_update_plugins`: what the app's "Copy from …" copies. Only those somebody has set |

**Stays on each server:** which profile is chosen (also for downloads), downloads, how well sources did (`link_stats`), next
episodes (`up_next`, looked up again), mpv, Chromium and download settings, NSFW visibility, sessions. What only a client keeps,
such as recent searches and subtitle looks, isn't on the server at all.

NSFW titles are never in the history. Their bookmarks and episode marks are stored on every server today and sync like the rest,
hidden by the same rules.

**A server in dev mode** knows plugins by name only, so it neither sends nor takes `repo` and `plugin`. When it leaves dev mode, they
are merged as when joining.

### Watched marks

`Store.saveProgress` never clears a watched mark, but `setWatched` can. With one timestamp for both, this goes wrong: an episode
is marked watched on A, B was offline and plays the same episode for a minute, and B's newer row takes the mark away. So a save of
a position changes only `position`, and touches `watched` just when it sets the mark.

Marks exist without a history entry: a title can be marked without having been played. They have to be found in `progress` itself,
not through `history`.

### Plugin settings

Plugins keep caches in the same preference files as their settings. In one real `app.json`, 104 KB were cached links, cookies and
a user agent, which are worthless or harmful on another machine. So a key is synced when **a person** saved it:

- `PUT /plugins/{name}/settings` sends the keys whose value the form changed. What a plugin writes by itself is never sent.
- When a server first fills the hub, it sends the keys a plugin declares (`SettingsSchema`), and for a plugin that declares none
  what is in its own files. Never the shared `app` file as a whole.
- Taking a key sets that key and leaves the rest of the file (`PluginPrefs.set`), and loads the plugins that use the file again:
  many read their settings only then.
- What a plugin declares shows once it is loaded, so joining waits up to a minute for the installed plugins. Settings of a plugin
  that is off stay where they are until somebody saves them.

`sync_plugin_settings`, a setting of each server, leaves them out. What the hub has already stays there.

## How it works

**On a server** (`:core`, so that the desktop, Docker and the app have it). One table, `sync_items(kind, key, changed, deleted,
dirty)`, beside the ones there are. `Store`, `Settings` and the plugin settings route write to it in the same transaction as the
change, and only while the server is connected. Unsent rows wait there, so an outage or a crash loses nothing.

**One request** does both ways, `POST /api/server/sync`. All of them take an API key and `serverId`, `serverName`:

| | Sent | Answered |
|---|---|---|
| `/api/server/sync` | `generation`, `since` (the last `seq` seen), `changes` | `generation`, `seq`, `now`, `changes` made after `since`, `more` when there are too many for one answer; or `{generation, now, replaced: true}`, and nothing was taken, when the hub's data is another than `generation` |
| `/api/server/sync/status` | | `generation`, `seq`, `now`, `counts` of what isn't deleted, by kind |
| `/api/server/sync/replace` | `generation`, `upload` (any name for this upload), `first`, `last`, `changes` | `generation`, `seq`, `now`. With `last` the uploaded batches take the place of everything, under a new `generation`. 409 when somebody else was faster |

A change is `{kind, key, value, changed}`, with `value` null for a deletion. A request can have 1 MB, an item 256,000 characters.

- The hub takes a change when it is newer than what it has. At the same time, the one it has stays. Each change taken gets the
  next `seq`. Servers follow `seq`, not time, so a slow clock can't hide a change.
- Times are the server's own, corrected by the difference to `now`. The hub lets no time be more than 5 seconds ahead of its own. A change to
  something a server knows is always later than what it knows, even if the clock says otherwise.
- A server takes what the hub has, unless it has an unsent change of its own that is newer. So servers can't stay different, not
  even with a wrong clock. Applying keeps the change's time, isn't
  marked for sending, and drops the title's `up_next`.
- `generation` is random, so a hub that was emptied or set up again is noticed too. An empty one is never taken over: the server
  stops syncing and asks.
- Deletions are kept as items without a value, for good. They are small, and a server that was away for a year must still see them.
- The hub stores this in a Durable Object of its own (`SyncStore`), so that password hashing doesn't hold it up. The 4 KB limit on
  requests stays for sign-in; sync gets a larger one and sends in batches.

**When**

- Sending: 5 seconds after a change. Positions, which players save every 5 seconds: every 30 seconds, or 8 seconds after the last
  one, which is when something was paused or stopped.
- Asking: at start; when a client asks for the history, Continue watching, the library or where to resume, and the last time was 20
  seconds ago, waiting at most 1.5 seconds for the hub; and every minute while a client did so in the last five.
- The app sends at once when it goes to the background.
- A WebSocket can replace the asking later, if a minute turns out to be too long.
- Without the hub everything works as it does now.

## Joining

1. The server asks the hub how much it has.
2. **Empty hub:** it uploads its own data. Nothing changes on the server.
3. **Otherwise it asks**, and says what is at stake ("12 history titles, 2 library titles, 3 repos"):
   - **Use the hub's data** (preselected): everything under [What syncs](#what-syncs) is replaced. Plugins from repos the hub
     doesn't have are removed with them.
   - **Merge:** both together, the newest where both have the same item. The hub's repos come first, or a provider could change its
     name on every other server. Nobody noted when a setting was changed before, so the hub's stay; if both have changed profiles,
     it asks which to keep.
4. Before either, everything that syncs is saved to a backup (`sync-backups/`, the last five are kept). Restoring one puts it back
   and leaves the hub, which would only replace it again. A backup is also made before a restore, and when another server replaced
   the hub's data.

Local repos, downloads, sessions and plugin caches stay in every case.

**Replace the hub's data with this server's** (Settings → Sync, asks first) is for servers connected in the wrong order, or for
starting over. It empties the hub and gives it a new `generation`. The other servers see that, back themselves up and take the new data;
changes they had not sent yet are dropped.

**Disconnecting** leaves the data where it is and forgets `sync_items`. Joining again is joining for the first time, so a title
deleted in between can come back with "Merge".

## Security

- Whoever has a key can add a repo and turn on a plugin on every connected server, which is running code there. Devices that are
  signed in can already do that to their one server.
- The key is stored on the server in a file only its owner can read, in the app through `SessionVault`, and never leaves through
  the API.
- The hub keeps only hashes of keys.

## Steps

1. **Hub: folder, API keys, Servers page** (done 2026-12-30). See the contract in [authentication.md](authentication.md#worker-mode).
2. **Hub: `SyncStore` and `/api/server/sync`** (done 2026-12-30), with tests for order, ties, deletions, batches and `generation`.
3. **History and library** (done 2026-12-30). `sync_items`, the hooks in `Store`, joining, the backup, "Replace the hub's data", and Settings → Sync
   on the web; `CLOUDSTREAM_SYNC_URL` and `CLOUDSTREAM_SYNC_KEY` for Docker. Useful on its own. Test: two servers with their own
   data folders against a local Worker, one of them offline for a while.
4. **Repos, plugins, profiles, playback settings** (done 2026-12-30), in `SettingsPart`. Applying them must not send them back
   (`Settings.onSaving` is only called for changes made here).
5. **Plugin settings**, with the switch to leave them out (done 2026-12-30), in `PluginSettingsPart`.
6. **The app:** Settings → Sync, for "This device" and for a desktop server alike (done 2026-12-30). When the app goes to the background
   it sends what waits, as Android may end it. Left: a real phone and TV, and the release.
