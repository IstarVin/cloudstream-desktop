# "This device": the Android app without the desktop server

Status: steps 0 to 4 are done, and step 5 as far as emulators go. Left: a real phone and a real TV, then the release. The plan was checked
against the code on 2026-12-27.
Branch `feat/on-device-server`. The throwaway test app is on `spike/android-local-runtime` and is not for merging.

## Goal

Plugins run only on the desktop server today, so the app is useless when that server can't be reached. The app gets a
trimmed server of its own, listening on `127.0.0.1` inside the app's process. It shows up in **Switch server** as
**This device**, and the rest of the app talks to it through the same `/api` as any other server.

### In the first version

- Home, search, titles, links, playback, the stream proxy and subtitles. A search starts with twice as many
  providers as there are processors (4 to 12), and the next one gets its turn when one has answered or taken 2 seconds; at most two
  browser checks start at once (`Slots`).
- Installing, updating, rolling back and configuring plugins from repos.
- History, bookmarks, resume, up next and skip times, kept on the device.
- Phone and TV.

### Not in the first version

- Downloads. The server's need yt-dlp and aria2c, and Android needs a downloader of its own. Built since, see
  [Downloads](#downloads).
- Syncing history and bookmarks with the desktop. Built since, through the hub: see [SYNC.md](SYNC.md).
- mpv, casting, the web UI, dev-mode plugins, Dolby/DTS conversion, and serving other devices.

## Decisions

| Decision | Why |
|---|---|
| A server in the app's process behind the existing `/api` | Every screen already uses that API. Calling plugins directly would mean a second data layer, and many streams need the local proxy anyway |
| One shared `:core` module, not a copy | The rules for links, the proxy and repos change often; a copy would drift |
| The app loads the `.cs3` as published | It is Android code. dex2jar and `LinkageCheck` are for the desktop |
| History and bookmarks separate at first | Decided 2026-12-26. Since 2026-12-30 they can sync, see [SYNC.md](SYNC.md) |
| No downloads at first | Decided 2026-12-26. Built since 2026-12-27, see [Downloads](#downloads) |
| Starts with no plugin repo | Decided 2026-12-27. First use leads to adding one or copying the setup, not to the desktop's default repo |
| No automatic switching between servers | The two have different histories, so a silent switch would look like lost data. The app offers the switch instead |
| The official app is a reference for behaviour only | It is GPL-3.0. We write our own code, see [Licensing](#licensing) |

## Step 0: does it work? Yes

Debug build of the test app on an x86_64 emulator (Android 14, WebView 113), with the 37 plugins of the local extensions repo.

| Question | Result |
|---|---|
| Do plugins load from their `.cs3`? | 36 of 37. Fetcharr needs the official app's `VideoClickAction`; the desktop leaves it out too |
| How long does loading take? | 0.33 s one by one, 0.4 to 0.75 s in parallel |
| Memory | 63 MB before loading, about 77 MB after, 149 to 167 MB with six to eight searches at once |
| Links | Nine plugins gave links. OmniStream gave 60 in 31 s |
| Cloudflare | Six protected sites passed, about 7 to 20 s each |
| Ktor on loopback | Answers 0.5 to 0.9 s after a cold start |
| Size | The whole test app is 19 MB, so at most that much on top of the app's 56 MB |

Dulo, MkvDrama and StreamCorner gave no links, and failed on the desktop runtime too (CDN down, shortener 404, domain gone).

**Not tested:** playing a stream, a real phone or TV, ARM, any Android version but 14, and a plugin that drives a raw
WebView (StreamCorner's site is down).

The test app can already try a real phone and TV: ARM, and Cloudflare on the TV's own WebView. Do that as early as possible.

## Architecture

```
                 :shared   DTOs, ranking, playback rules (unchanged)
                    |
                 :core     routes, catalog, links, proxy, store, plugin host, repos
                 /     \
          :server       :android-host
  Chromium, dex2jar,     PathClassLoader, WebView,
  JDBC SQLite, mpv,      bundled SQLite, one token
  downloads, casting,        |
  sign-in, web UI         :android   the app
```

- `:core` is a plain Kotlin/JVM module, as `:shared` is. It compiles against `library-jvm` with `compileOnly`; each host
  brings its own build of the library at run time (`library-jvm` or `library-android`, same commit).
- Packages stay `desktop.*`, so the move is a `git mv` and history follows.
- `:core` must not depend on `compat/*`. The shims define `android.*` classes and may never end up in the APK.

### What goes where

| Package | To `:core` | Stays in `:server` |
|---|---|---|
| `api` | `Catalog`, `Mapper`, `Failures`, `Routes` (`apiRoutes`), `Answers` | `DesktopRoutes` (`desktopRoutes`, `webRoutes`) |
| `config` | `Settings` | `Config`, `Paths`, `Toml` |
| `db` | `Database` over a small `SqlConnection`, with the migrations; `Store`; the `DownloadRow` class; `Jdbc.kt`, which only needs `java.sql` and which the tests use | The sqlite-jdbc dependency |
| `links` | `LinkService`, `ClientStreams`, `StreamProxy`, `Cenc`, `HlsDecryptor`, `MkvSubtitles`, `MpdBaseUrls` | `AudioConverter`, `FragmentedMp4` |
| `player` | `SkipTimes`, `UpNext` | `Playback`, `MpvManager`, `MpvIpc`, `MpvTracks` |
| `plugins` | `PluginHost`, `PluginSource`, `RepoSource`, `SettingsSchema`, `ModuleInfo` | `DevSource`, `GradleBuilder`, `Cs3Converter`, `LinkageCheck`, `AndroidStubs`, most of `PluginRuntime` |
| `auth` | `Secrets` (without `RateLimit`), the stream tickets | Everything else |
| `cast` | Nothing | Everything |
| `download` (moved later, see [Downloads](#downloads)) | The queue, its store and file names, the links, the engine interface | The yt-dlp and aria2c engines, `ToolLedger` |
| `desktop` (`Server.kt`) | The JSON setup and the error answers every host gives | Start-up, compression, sockets, the errors of mpv, Chromium, conversion and sign-in |

### The seams

| Seam | Used by | Desktop | Android |
|---|---|---|---|
| `Database` with a small `Row` instead of `java.sql.ResultSet` | `Store`, `Settings`, `SkipTimes`, `DownloadStore` | sqlite-jdbc | `androidx.sqlite` bundled driver |
| `PluginLoader`: a file in, a loaded plugin with its preference files, link problems and `close()` out | `PluginHost` | `URLClassLoader`, android.jar stubs, `LinkageCheck` | `PathClassLoader` on a read-only copy |
| `PluginPackage`: which of the repo's files to fetch and how to make it loadable | `RepoSource` | The jar, else the converted `.cs3` | The `.cs3` as it is |
| `PluginPrefs`: read, list and replace a plugin's preference files | `PluginHost`, the plugin settings routes | `DesktopContext` | A `ContextWrapper` that records what the plugin opens |
| An optional dev source | `PluginHost` | `DevSource` and `GradleBuilder` | None |
| `canChange(call, key)` for guarded settings | `PUT /api/settings` | Loopback only, as now | Never |
| `nsfwGranted(call, provider)`: a device that was cast a title may open it | `/load`, `/links`, `/progress`, `/bookmarks` | `DeviceHub` and `Auth` | Never |
| What `/status` says about mpv, downloads and the caller | `/status` | `Playback`, the download tools, `Auth` | No mpv, a built-in downloader |
| The settings' defaults | `Settings` | `Config`, from `config.toml` | A fixed set: every key `Settings` reads, `plugin_source` at `repo`, no repos |

Three of these need care:

- `PluginSource` is a `sealed interface`. It has to stop being one, because `DevSource` ends up in another module.
- The guard on `plugin_source`, `plugin_repo_url` and `mpv_extra_args` is "loopback only". On a phone **every** call is
  loopback, so carrying the check over as it is would allow all three.
- `Settings` fails on a key without a default (`bool` and `long` cast it), so a key left out breaks the route that reads it.

### Routes

| Shared (`:core`) | Desktop only |
|---|---|
| `/proxy/…`, `/status`, `/providers…`, `/search`, `/load`, `/links`, `/links/report` | `/play`, `/play-title`, `/player/…`, `/cast…` |
| `/stream`, `/subtitle`, `/embedded-subs`, `/skips` | `/convert`, `/convert/info` |
| `/downloads…`, `/history…`, `/continue`, `/progress`, `/resume`, `/bookmarks` | `/browser…` |
| `/settings`, `/plugins…` | `/plugins/rebuild`, `/plugins/build-log`, `/auth/…` |

The app must not call the right-hand column on "This device". It knows that from the server entry itself, so the API needs
no new "capabilities" field and older servers keep working.

One exception: the app asks `/api/auth/status` whether a server is up, what it is called and whether the session still counts
(`Servers.check`, `Api.reachable`, the settings). The phone's server answers that one address of `/auth/…` itself.

The error answers are part of the API too. The player takes a 410 to mean that its links have expired.

## Step 1: split the server (done 2026-12-27)

The desktop must behave exactly as before. Each part builds and passes the tests on its own.

1. **Cut the seams in place.** Add the interfaces above inside `:server` and move the desktop code behind them.
   No files move.
   - Drop the `ChromiumUnavailableException` case from `describe()`; the general case already shows its message.
   - Move the stream tickets out of `Auth`, which `StreamProxy` needs and the phone doesn't have.
   - Move `ModuleInfo.read` (it parses Gradle files) to `DevSource`.
   - Pass `PluginHost` its folders, instead of `Config` and `Paths`.
   - Move `limitRequestsPerHost` and `setSyncIdPrefixes` out of `PluginRuntime`; both hosts need them.
2. **Create `:core`** and `git mv` the files. `internal` stops at the module, so what stays behind needs these made public:
   `passes` (`Engines`), `Secrets` (`Auth`, `LocalBackend`), and for `PlaybackTest` the constructor of `Catalog` and
   `LinkService.expire`. The other tests that use `internal` code move along with it.
3. **Split `Routes.kt`** and its `Services` class into a shared and a desktop part, and the JSON setup and error answers out of
   `Server.kt`.
4. **Move the tests** that only touch `:core` (proxy, links, store, catalog, repos, skip times). Tests of Chromium, mpv,
   downloads, sign-in and conversion stay.
5. **Update what names modules:** `settings.gradle.kts`; CI (`:core:test` next to `:server:test`); `scripts/release.py`, where
   `core/` counts for both the server and Android, and `compat/android-shim/` for Android as well; `CLAUDE.md`. The Dockerfile
   copies the whole tree and needs no change.

**Done when**

- `:shared:test :core:test :server:test` pass, with no fewer tests in total than before.
- The startup check still finds the Chromium `WebViewResolver` ahead of the library's.
- A server from the new jar, run beside the live one with its own data folder, opens a copy of an existing database, loads
  plugins in both modes, and plays in the web UI, in mpv and in the current Android app.

## Step 2: `:android-host` (done 2026-12-27)

An Android library with one entry point, `OnDeviceServer`: start, stop, and the address and token to use. The services stay for
as long as the process does, because loaded plugins can't be unloaded; stopping only closes the port.

- **Plugins.** Copy the `.cs3` to private storage, make it read-only (Android 14 refuses writable dex), load it with
  `PathClassLoader`, and read the entry class from `manifest.json`. `Extractors` first, the rest one by one: parallel loading
  wasn't faster. `Plugin`, `CloudStreamApp` and `DataStore` compile unchanged from `compat/android-shim`'s source folder.
- **Plugin settings.** The generic form keeps working through `PluginPrefs`, including keys a plugin asked for but never saved.
- **HTTP client.** The first interceptor turns anything but an `IOException` into one. OkHttp rethrows the rest on its own
  thread, and on Android that ends the app.
- **Cloudflare.** The library's `WebViewResolver` works as it is. Our `CloudflareKiller` opens the page in an off-screen WebView
  until `cf_clearance` appears, one per site at a time, and repeats the request on the same chain. A new call from inside the
  interceptor can deadlock on OkHttp's per-host limit. A device without a WebView gets a plain message, not a crash.
- **Database.** The bundled SQLite, because the server's upserts need 3.24 and Android 8 to 10 ship an older one.
- **Older Android.** Replace the calls Android 8 lacks: `URLDecoder.decode(String, Charset)` in `StreamProxy` and
  `CompletableFuture.delayedExecutor` in `PluginHost`. CI checks that `:core` only uses what API 26 has (`:core:animalsnifferMain`).
- **Newer Java calls in libraries.** NewPipeExtractor uses `URLDecoder`, `URLEncoder` and `Collectors` calls from Android 13, so the
  app turns on core library desugaring with `desugar_jdk_libs_nio`. Rhino calls `BigInteger.intValueExact` (Android 12); see on
  Android 8 whether a plugin gets there.
- **Background.** In repo mode `PluginHost.watch()` wakes every 2 s to see whether 6 hours have passed. Make it sleep until then.
  A start counts too: Android ends the app many times a day, so the app's server reads the repos at a start only when the last
  time was 6 hours ago or a repo has given nothing yet, and installs updates 30 s later. The desktop does both at every start.
- **Logging.** `:core` logs through SLF4J, which says nothing on Android without a binding to `Log`.
- **Access.** Listen on `127.0.0.1` only, on a free port the system picks. Make a new random token at each start, keep it in
  memory, and refuse every request without it: any app on the phone can reach the port.
- **Stopping.** Take no new requests, but finish the open ones first.
- **Releases.** Add `android-host/` to the Android paths in `scripts/release.py`.

**Done when** an instrumented test installs a plugin from a local test repo, loads it, resolves a link and reads the stream
through the proxy, on Android 8 and on a current version. The `DatabaseTest` cases pass on the bundled driver too.

Run them with `ANDROID_SERIAL=<disposable emulator> ./gradlew :android-host:connectedDebugAndroidTest`. The plugin they install is
built from `android-host/test-plugin`.

## Step 3: the app (done 2026-12-27)

- **Server entry.** "This device" is an ordinary `SavedServer` with an address that never changes, `http://this-device.invalid`, so
  everything kept per server stays with it. An interceptor in `Api` sends its requests to the current port with the current token
  (`data/ThisDevice.kt`). Neither is saved.
- **Starting.** Requests made while the server starts wait for it, so the screens just show that they are loading. If it was in use
  when the app closed, it starts with the app, without blocking `App.onCreate`. Leaving it stops the server 20 seconds later: the
  closing player sends its last position in the background.
- **Where it is offered**
  - Switch server: always listed, last, and it can't be removed. Home's shortcut then shows as soon as one other server is saved.
  - Sign-in: "Use without a server".
  - Where the app says "Can't reach the server" (`ErrorBox`, `LoadError`, the title page, the settings): "Use this phone instead".
  - On "This device", when a desktop that was left because it couldn't be reached answers again: "Switch back" on Home. Never by
    itself, and not for a desktop that was left on purpose.
- **First use.** With no plugins yet, Home leads to adding a repository, or to copying the setup (step 4).
- **Left out on this server** (`LocalOnDevice`, `Api.onDevice`). The casting socket, "play on" and now
  playing; the settings pages Desktop player and Server browser; the browser-check banner; approving other devices;
  signing out.
- **Plugin settings.** A plugin that declares none used to be editable in the web app only. The app now lists what it keeps, by the
  plugin's own names, on every server.
- **Wording.** Texts that say "the server" or "the desktop" have a version for this mode.
- **Playback** goes through the player as it is. The playback service already keeps the process alive with the screen off.

**Done when** the app can be installed on a device that has never seen a server and play something from a repo added on it.
Switching back and forth keeps each side's own history, and the TV flow works with the remote alone. (Walked through on emulators,
a phone and a TV, both Android 14, with the test plugin.)

## Step 4: copy the setup (done 2026-12-27)

This is what makes the fallback ready *before* the desktop goes away. The code is `data/Setups.kt`.

- **Taking the copy.** While a desktop is in use, the app copies its setup at most once a day, five seconds after it comes on screen.
  Each desktop has its own copy, in one file encrypted with `SessionVault`, like the session tokens. Forgetting a server drops its copy.
- **Using it.** The first time "This device" is used, the newest copy is applied, unless a repo or plugin was set up here already.
  After that it only happens on request: Plugins, "Copy from …", which reads the desktop as it is now and falls back on the copy.
  Repos and plugins are added to those on the device; the other settings are replaced. A message says what was copied, and a dialog
  if something couldn't be. The app can move to another server meanwhile, so all of it goes through an `Api` bound to this device.
- **Copied:** plugin repos, which plugins are on, source profiles, auto-play, skipping and the plugin update setting.
- **Asked first:** plugin settings, as they can hold logins. "Copy plugin settings too" is off until it's turned on, on the desktop's page
  for the daily copy and next to "Copy from …" for a copy by hand. The choice is
  made per server. Turning it off takes them out of the copy, and if that can't be saved, the whole file is deleted.
  A plugin whose settings can't be read doesn't stop the copy; it's named, and tried again after an hour.
- **Not copied:** history, bookmarks, mpv, Chromium and download settings, and repos that aren't on the web.
- **A desktop in dev mode** knows its plugins by name. They are matched against the desktop's repos once the device has read those, the
  earliest repo first, and the message names those that none of them has.
  Names from a repo that can't be read yet are remembered and tried again whenever the app opens on "This device".

**Done when** the server is stopped and one tap on "Use this phone instead" leads to a working Home with the same plugins. (Walked
through on the phone emulator, with a stand-in desktop in both modes. `SetupsTest` covers what can go wrong on the way.)

## Step 5: test and release

| Where | What | State |
|---|---|---|
| Emulator: Android 8, 10, 14 | Install, load, links, TLS to current sites | Done 2026-12-27, see below |
| Desktop | Everything in step 1's list once more | Done: the new jar in the web UI, in mpv and with the released app 0.1.3 |
| Real phone (ARM) | Playback of HLS, DASH, MKV with subtitles and an interceptor-only source (AnimeX); screen off; the app closed by the system while paused; reading a QR code with the camera | To do |
| TV, a slow one if possible | Startup, memory, Cloudflare on its WebView, the remote | Remote and app tests done on the emulator (Android 14); the rest to do |

`RealSitesTest` in `:android-host` takes a plugin repo and goes from every provider's home page to the first bytes of a stream. With the 37
plugins of our extensions repo, on 2026-12-27:

| | Reached a stream, of 36 providers | Memory at the end | Whole run |
|---|---|---|---|
| Android 14 (WebView 113) | 21 | 275 MB | 159 s |
| Android 10 (WebView 74) | 19 | 209 MB | 139 s |
| Android 8 (WebView 69) | 19 | 212 MB | 152 s |
| Desktop, the same walk | 21 | | |

- The providers that failed are nearly the same everywhere, desktop included: the sites were down, gave no links or want a setting.
- GoPlay, NTVStream and PPVst only worked on Android 14. They drive a WebView of their own, and the older images have an old one; a real
  device updates it. NTVStream and PPVst don't load on the desktop at all, which has no `Looper`.
- No TLS failure on Android 8, so Conscrypt isn't needed.
- The emulators have x86 images, so nothing here ran on ARM.

The debug build is its own app, so testing on a phone leaves the installed one alone.

## Downloads

Status: planned 2026-12-27. Steps 0 to 5 are done, and step 6 as far as emulators go. Left: a real phone and a real TV. Not released yet.

The queue existed on the desktop, and the app had the Downloads screen, hidden on "This device". What was missing: a downloader that
needs no programs of its own, and a way to keep going in the background.

### Decided 2026-12-27

| Decision | Why |
|---|---|
| Files go to the app's own external folder (`getExternalFilesDir`) | Plain file access without a permission. Uninstalling deletes them; "Save to Downloads" makes a copy that stays |
| Wi-Fi only by default, with a switch | Videos are large |
| Downloads go on after switching to a desktop, until the queue is empty | They were asked for, and the port they need can stay open that long |
| SD cards and USB drives through a folder picked in Android's own picker, added the same day as step 7 | Any folder, also one that outlives the app, without a storage permission |

### Steps

0. **Try HLS without ffmpeg**, the main risk. Done, see [below](#step-0-hls-without-ffmpeg). Either remux to one MP4 with Media3's extractors and muxer (preferred: one file that seeks,
   can be shared and holds separate sound), or join the segments as they are (no separate sound, and fMP4 needs an index to seek).
   Try TS, fMP4, separate sound and a discontinuity.
1. **Move the queue to `:core`** (done 2026-12-27), merged on its own, with the desktop behaving as before. `DownloadManager`, `DownloadStore`,
   `DownloadNames`, `PluginDownloadLinks`, the engine interface and the `/downloads` routes move; yt-dlp and aria2c stay in `:server`.
   Seams: `PartialFiles` (what an engine's unfinished files are worth), `cleanUp` (`ToolLedger` on the desktop), `ServerAddress` (asked
   for at every attempt), and `DatabaseException`, which both database drivers throw instead of their own. A desktop with the change and
   one without did the same with an encrypted stream: pause, resume, killed halfway, finished, played from disk.
2. **Engines in `:android-host`** (`device/download`, done 2026-12-27), over OkHttp. Files: ranges, resume, a check that the host still has the same file, one connection
   at first. HLS: the best variant, segments in parallel through the proxy (which decrypts them), whole segments kept for a
   resume, then remuxed or joined as step 0 found.
3. **`OnDeviceServer`** (done 2026-12-27). The engines send its token and read its port at every attempt. The port stays open while
   downloads run or wait, also after the app has left this server. A "Downloaded copy" is named by its path alone, so its link doesn't
   depend on the port.
4. **Background** (`DownloadKeeper` in the app, done 2026-12-27). A user-initiated data transfer job from Android 14, a `dataSync`
   foreground service before that (from Android 15 that type is limited to 6 hours a day). Both show a notification and can only be
   asked for while the app is on screen. The queue holds while there is no Wi-Fi (`DownloadNetwork`), as it does for a full disk; a
   cable counts as Wi-Fi. On the Android 14 emulator a download waited for Wi-Fi with mobile data on, and finished after its process
   was killed, also with the app on a desktop server.
   A TV box is slow and has little memory, so since 2026-12-30 the downloads share it (`Turns`): segments go straight to the disk and all
   downloads together have as many under way as "Connections per download" says (at least 4), one video is put together at a time, and
   while the app plays a video they fetch one thing at a time between them and put a video together at a quarter of the speed. One that runs
   out of memory waits like after a lost connection. A stream takes up its size twice until its video is whole, so it stops early when that
   won't fit.
   Downloads that only wait for their next try, or for room on the disk, keep nothing awake: the job ends after 10 seconds of that and
   the system starts it again after a minute, then two, four and so on. (The service before Android 14 has to stay, since it couldn't be
   started again from the background, but it lets the device sleep.) What a killed process left is no reason to load all plugins whenever
   the app opens on a desktop server: the server starts for it once there is the network it needs, through the job or the service. Tried
   on 2026-12-30 on Android 14 (no Wi-Fi, a full disk, killed while waiting) and on an Android 11 TV image (no Wi-Fi).
   Since 2027-01-01 the notification (`DownloadNotices`) is a Live Update from Android 16 on while something downloads: pinned at the top,
   with a chip in the status bar and a bar with a part for each download of the round. Waiting ones, and all of them before Android 16, get
   an ordinary silent notification with the same words. (The first release of Android 16 only promoted colorized
   notifications, which later ones refuse, so there it has the bar but isn't pinned.) A round (`DownloadRound`) is all that has been in the queue since it last had
   nothing to do; it is kept in memory. Once one is paused or over, a notification that isn't the job's says so, with "Resume" or "Watch".
   "Resume" may have to start the process and the server, and asks for the job at once: the system allows that only for a few seconds
   after the tap. Titles from NSFW plugins are never named and have no poster there.
5. **The app** (done 2026-12-27). The tab, the buttons and the settings page show on "This device" too, with "Download only on Wi-Fi"
   there alone. `DownloadToolsDto.builtIn` says that no tools are needed. "Save to Downloads" copies the file itself (`SavedCopy.kt`):
   the system's downloader can't reach `this-device.invalid`. Deleting always deletes the files, which nothing else would list. With the
   first download the app asks once to show notifications. A finished download plays in airplane mode, also after a cold start.
6. **Test** on Android 8, 14 and the newest: the app killed on the way, no network, a full disk, switching servers, playing in
   airplane mode (done on emulators 2026-12-27, see [below](#step-6-on-emulators)). Then a real phone and TV.
7. **A "Download folder" setting** (done 2026-12-27, `download_folder`, only on "This device"). Downloads are still made in the app's own
   folder, since the engines need real files, and moved when they are whole and have their subtitles. The way there is `FinishedFolder`
   in `:core`, which `PickedFolder` implements over `DocumentsContract`; `file_path` then holds the document's address.
   - The queue goes on during a copy. The file stays playable throughout, and the row points at the copy only once that is on the disk.
     `downloads.leaving` remembers what is still to be moved or deleted, so a killed process is made up for.
   - With the folder away or full, the file stays in the app's folder and is tried again every minute and when the list is opened. A
     copy that fails otherwise (a film over 4 GB on FAT32) is tried three times, then again after a restart or with another folder.
   - Changing the setting moves nothing that is already downloaded, and both places are still played from and deleted from.
   - For a moment a download takes up its size twice.

The same kind of picked folder, read only, holds the files of the source "Local" on this server: see [LOCAL_SOURCE.md](LOCAL_SOURCE.md#on-android).

### Step 0: HLS without ffmpeg

A throwaway test on 2026-12-27, on the Android 14 emulator (x86_64), with Media3 1.11.1 and streams made by ffmpeg (H.264 720p unless
noted). Segments were read as one file by `MediaExtractorCompat` (now in `media3-inspector`) and written by `Mp4Muxer`. "Plays" means that
ExoPlayer opened the result, sought to three quarters and was ready there.

| Stream | Remuxed to MP4 | Joined as it is |
|---|---|---|
| TS, AAC | Plays | Plays |
| fMP4, AAC | Plays | Plays, but the seek landed at 33 s instead of 45 s |
| Picture and sound apart (TS) | Plays, sound still 0.395 s late as in the source | Not possible |
| A discontinuity (TS) | Plays, 60 s | Shows 30 s of 60 |
| TS, AC-3 or MP3 | **The muxer refuses the sound** | Plays |
| fMP4, HEVC and E-AC-3 | **The muxer refuses the sound**; 1.12.0-rc02 lists E-AC-3 | Plays |

- 15 minutes (467 MB) took 10 s and about 42 MB of memory. Decoding the finished files on the desktop gave no errors.
- A TS loses its last picture in the remux (1438 of 1439), once per discontinuity. Nobody will see it.
- Separate renditions need one shared `TimestampAdjuster`, or their offset is lost; a discontinuity needs a new one and the time so far.
- The muxer refuses a format only when it writes the index, so the engine checks the sound's format before it starts.
- The ID3 track of a TS is to be left out.

So: remux to MP4. A TS with AC-3, E-AC-3 or MP3 and no discontinuity is joined and kept as `.ts`. For anything else the muxer can't
hold, the download goes on to the next link. Look again at E-AC-3 when Media3 1.12 is out and libass is built against it.

Found while building the engine (`HlsEngineTest`):

- Separate sound in fMP4 keeps its offset when the fragments' own times (`tfdt`) say it. ffmpeg's default is an edit list, which gets lost.
- With sound of its own, what sound the picture's segments have is left out, as a player does.
- A TS, an fMP4 and bare AAC don't share a clock. Between those, picture and sound start together.
- Whether the MP4 can hold the stream is found out from its first segments, before the rest is fetched.

### Step 6: on emulators

2026-12-27, with the test plugin and a slow site on the computer. The device tests pass on all three.

| | Android 8 | Android 14 | Android 17 |
|---|---|---|---|
| Downloads with the app in the background | Yes (service) | Yes (job) | Yes (job) |
| Waits for Wi-Fi with mobile data on, then goes on | Yes | Yes | Yes |
| Process killed on the way | Started again, goes on | The same | The same |
| Plays without a network | Yes | Yes, also after a cold start | Not tried: opening the player crashes the emulator's system |
| "Save to Downloads" | Yes, after asking for storage | Yes | Not tried |
| Too little room at the start, and halfway | Not tried | Waits, goes on when there is room | Not tried |
| App on a desktop server meanwhile, also when killed | Not tried | Finishes | Not tried |

- The Android 17 image (`android-37.0;google_apis`) restarts its whole system now and then, in its own graphics driver. Three-button
  navigation and `-gpu host` make that rarer; pressing Home still does it.
- Android 8's own `MediaExtractor` doesn't see that a file's sound starts later than its picture. The player does.

The download folder, on Android 14 with the real picker: a folder in the shared storage and one on a virtual SD card; playing from it
without a network after a cold start, with the saved subtitle; the card out while a download finished, and full; deleting from a folder
picked earlier.

**Not tested:** the download folder on Android 8 and 17, a real SD card or USB drive, a kill in the middle of a move, downloads from real sites, "This device" downloads on a TV, and any real device.

## Licensing

Our source stays MIT. The Cloudstream library, NewPipeExtractor and NiceHttp are GPL-3.0, so a build that includes them has to be
distributed under GPL-3.0 as a whole. That is already so for the server jar and the Docker image, and will be for the APK.
This is our reading, not legal advice.

Done:

- The texts are in `licenses/`. The build adds `third-party.txt`, a list of every library with its license and notices
  (`gradle/notices.gradle.kts`), and fails on a library that doesn't say what it is under. The app shows them under App updates; the
  server jar has them in `web/licenses`, linked from the web UI's settings; the Docker image has them in `/usr/share/doc`.
- The README says that the source is MIT and the builds are GPL-3.0.
- ML Kit, which read QR codes, is proprietary and can't be in such a build. ZXing took its place.

For every release:

- Say in the notes of the first one that the builds are GPL-3.0.
- Keep each release's tag on the exact source it was built from.
- Copy nothing from `recloudstream/cloudstream` into this repo.

One open question: `fuzzywuzzy`, which plugins expect, says "GPL 2" without saying whether later versions count. If they don't, it
doesn't go with GPL-3.0. The official app has the same combination.

## Risks

| Risk | What we do |
|---|---|
| The split breaks the desktop | Seams first, moves second, tests after each. Compare with the live version before merging |
| Cloudflare on old TV WebViews | Test early in step 2. If a check can't pass by itself, show the WebView and let the person solve it |
| A plugin crashes the app, where it only failed a request on the desktop | The guard interceptor, a catch around every plugin call. A plugin the app closed on while loading is left out at the next start, and after two in a row until it is turned off and on |
| The system ends the WebView's process while the library's own `WebViewResolver` waits for a page, and the app goes with it | Known and not solved: the library doesn't handle it, and its class can't be replaced in the APK the way the desktop does. Our `CloudflareKiller` handles it. See how often it happens on a TV box in step 5 |
| Slow boxes with little memory | Measure in step 2. Loading a plugin when it's first used is the fallback |
| Old TLS on Android 8 and 9 | The official app adds Conscrypt for this. The test on Android 8 didn't need it |
| The APK grows | It didn't: 48 MB, from 56, since ML Kit is gone. R8 stays off, because plugins find these classes by name |

## Later

Solving Cloudflare checks by hand in a visible WebView, and
letting a TV use a phone as its server.
