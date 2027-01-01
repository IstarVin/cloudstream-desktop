# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A local Ktor server that runs Cloudstream plugins on the desktop JVM, serves a SvelteKit web UI, and plays streams in mpv. An Android/TV client (`android/`) plays locally with ExoPlayer and normally depends on the desktop server: plugins run there, unless the app is on "This device", its own trimmed server (`android-host/`). See [README.md](README.md) for user-facing setup, [docs/PLAN.md](docs/PLAN.md) for design history and findings, and [DESIGN.md](DESIGN.md) for the design system (the web UI is the visual reference; Android mirrors it).

## Commands

```bash
./gradlew :server:run                          # builds the web UI, loads plugins, serves http://127.0.0.1:6969
./gradlew :server:run --args="spike Dulo dune" # CLI check of one plugin (search + links), no web UI
./gradlew :shared:test :core:test :server:test # server tests (Chromium tests skip if Chromium isn't installed)
./gradlew :core:test --tests 'desktop.StoreTest'     # single Kotlin test class (add .method for one test)
./gradlew :android:assembleDebug :android:lintDebug  # needs ANDROID_HOME or local.properties sdk.dir
./gradlew :android:testDebugUnitTest           # Android unit tests
cd web && vp dev                               # web UI with hot reload; proxies /api, /proxy, /pair to a running server
cd web && vp check && vpr check && vp test     # web lint/format, svelte-check, tests (what CI runs)
cd web && vp test run src/lib/ranking.test.ts  # single web test file
cd extension && pnpm dev                       # browser extension with hot reload (pnpm dev:firefox for Firefox)
cd extension && pnpm format:check && pnpm lint && pnpm check && pnpm test   # extension checks (what CI runs)
python3 -m unittest discover -s scripts -p 'test_*.py' -v   # release tooling tests
```

- The web toolchain is **Vite+** (`vp`/`vpr`, from the local `vite-plus` package), with pnpm. Import from `vite-plus`, not `vite` (a lint rule enforces it). Svelte runs in forced runes mode.
- `./gradlew :server:processResources` runs `vp install` + `vp build` (the `webBuild` task), which writes the SPA into `server/src/main/resources/web/` (gitignored). `vp` must be on PATH for any server build that processes resources.
- `:android` and `:android-host` are included in `settings.gradle.kts` only when an Android SDK is found, so server-only checkouts build without them.
- Debug flags for the server JVM: `-Dcs.debug.failSources="Dulo Pickle,…"` (force source failures to exercise fallback), `-Dcs.debug.webview` (trace emulated WebView CDP events), `-Dcs.debug.tmdb=http://…` (ask a stand-in for TMDB).
- The builds are GPL-3.0 as a whole (the source is MIT). `gradle/notices.gradle.kts` puts `licenses/` and a generated list of the libraries into the APK and the server jar; it fails on a library whose license it can't find. Don't add proprietary libraries.
- Releases (Android `android-v*` tags, server `server-v*` tags, extension `extension-v*` tags, independent versions, notes in `release-notes/`) go through the `cloudstream-release` skill / `scripts/release.py`; don't tag by hand.

## Architecture

Modules (Gradle): `shared`, `core`, `compat:android-shim`, `compat:webview-cdp`, `server`, `android-host`, `android`; plus `web/` (pnpm, not Gradle-managed except through `server`'s `webBuild`) and `extension/` (pnpm, standalone).

**Core** (`core/`). The part of the server that any host of the plugins needs, with the same `desktop.*` packages as `:server`: catalog, links and the stream proxy, the download queue (`download/`, with the `/downloads` routes; a host supplies the `DownloadEngine`s), plugin repos and `PluginHost`, settings, the database schema and store, skip times, up next, the library of files on the server (`local/`: `LocalScanner` keeps the tables up to date with the folders, `LocalProvider` is the built-in source "Local" made of them; a host supplies the `LocalStorage`; `LocalMatcher` looks its titles up in TMDB with a person's own key, the build's from `TMDB_API_KEY` or a site's, and a keyless mirror when none works; see [docs/LOCAL_SOURCE.md](docs/LOCAL_SOURCE.md)), and sync with other servers through the hub (`sync/`: `SyncJournal` notes each change in the transaction that makes it, a `SyncPart` per kind of data reads and applies it, `SyncService` exchanges; see [docs/SYNC.md](docs/SYNC.md)). A host supplies `PluginLoader`, `PluginPackage`, `PluginPrefs` and a `SqlConnection`. It compiles against the Cloudstream library with `compileOnly` and must not depend on `compat/*`, since the Android app is going to run it too (see [docs/ON-DEVICE.md](docs/ON-DEVICE.md)). `LocalServer` for tests is in its `testFixtures`.

**Plugin runtime** (`core/.../plugins/` and `server/.../plugins/`). Cloudstream plugins are Android code; the server loads them on a plain JVM against `library-jvm`, so the compat modules stand in for Android APIs:
- `compat/android-shim` provides `Context`, JSON-backed `SharedPreferences`, `Log`, `Uri`, `DataStore`, `Plugin`, `Handler`/`Looper`, `Dispatchers.Main`, `CommonActivity.showToast` (logs) empty fragment and activity classes (needed only so the JVM verifier can load converted plugins' settings sheets), and stand-ins for the few app classes plugins reach for (account sync, AniList's response shapes, the plugin manager), which answer that there is nothing. `AndroidStubs` also layers the SDK's `android.jar` between the host and plugin class loaders (parent-first, so shims win).
- `compat/webview-cdp` supplies `WebViewResolver`, `CloudflareKiller`, `CookieManager` and a slice of `android.webkit.WebView` on one shared lazily-started Chromium over CDP. **It must come before `library-jvm` on the classpath** because the library ships its own `WebViewResolver`; a startup check and `WebViewResolverShadowTest` enforce this.
- Plugin sources (`PluginSource`): *dev mode* (`plugins.dev_path`, a local extensions repo built by Gradle with `server/src/main/resources/gradle/desktop-jars.init.gradle`, hot-reloaded when jars change) or *repo mode* (`RepoSource`: reads `repo.json`/`plugins.json`, hash-verifies downloads, keeps two versions for rollback; non-cross-platform `.cs3` plugins are converted dex→jar by `Cs3Converter`/dex2jar, in a JVM of its own since a big plugin needs gigabytes; `MethodShrinker` rescues methods dex2jar makes longer than the JVM's 64 KB). `LinkageCheck` verifies each plugin's constant-pool references against the host runtime at load. In repo mode plugins are kept per repo: a plugin's id is `Name@<repoKey>` (`RepoSource.idOf`), records/state/API paths are keyed by it, and a bare name still resolves to the earliest repo's copy. Same-named providers from a later repo get the id `Name (Repo name)` (`PluginHost.providerIds`). The plugin source mode may only be changed from loopback; the repo list (`plugin_repo_urls`) can also be edited by paired devices (Android/web), and removing a repo deletes the plugins installed from it.
- Dependency versions the plugins expect (OkHttp via NiceHttp, Jackson, jsoup, Rhino…) are provided by `server`'s classpath, because plugin jars don't bundle their `implementation` deps.

**Server** (`server/.../`). `Main.kt` wires config (`config/`, TOML at `~/.config/cloudstream-desktop/config.toml`), SQLite (`db/`), settings, `PluginHost`, then `Server.kt` (Ktor CIO + websockets). `api/Routes.kt` and `Catalog.kt` expose the REST/SSE API; `links/` resolves and proxies streams (`LinkService`, `StreamProxy` for HLS/DASH rewriting, ClearKey/CENC handling in `Cenc.kt`, MKV subtitle extraction; `AudioConverter` has ffmpeg copy the picture and re-encode Dolby/DTS audio to AAC for the web player's `player/converted.ts`, with `FragmentedMp4` restoring the file's own times); `player/` drives mpv over its IPC socket (`MpvManager`, `MpvIpc`, `Playback` for auto-play/fallback/prefetch, `SkipTimes` for AniSkip); `cast/DeviceHub` coordinates casting between browser tabs, the mpv player and Android clients; `auth/` issues per-device sessions (hashed in `sessions.json`; loopback is not trusted). The server signs devices in itself (`LocalBackend`: optional owner password in `owner.json`, device codes approved from an already signed-in device at `/activate`, a one-time `#claim=` link logged while nobody is signed in). Servers up to 1.1 could also sign in through a Worker; clients still handle that (`AuthStatus.mode`). Contract: [docs/authentication.md](docs/authentication.md). The Cloudflare Worker in `hub/` (`cloudstream-hub`) only stores what servers sync; its owner account opens a portal for the servers' API keys.

**`shared/`** holds the API DTOs and playback rules (link ranking, source profiles, auto-play, subtitles, skip) used by both the server and the Android app. The web UI cannot import Kotlin, so `web/src/lib/ranking.ts` (and types in `web/src/lib/types.ts`) reimplement the same logic; `testdata/*.json` cases are run by the Kotlin tests *and* the web tests to keep them in step (`next-up-cases.json` does the same for `NextUp` and `web/src/lib/next-up.ts`). When changing ranking or source-priority behavior, change both implementations and update the shared cases.

**Web** (`web/`). SvelteKit static SPA (`adapter-static`, fallback `index.html`) served by Ktor at `/`; also an installable PWA (`src/service-worker`). Client state lives in `*.svelte.ts` stores in `src/lib/` (player, cast, search, sources); data fetching uses TanStack Query against `/api`.

**Android** (`android/`). Compose + Media3 ExoPlayer + libass; talks to the same `/api` and casting protocol as the web client (`data/Api.kt`, `data/Cast.kt`). Has TV mode (D-pad/focus handling in `ui/Tv.kt`, `player/TvRemote.kt`); instrumented TV tests run with `ANDROID_SERIAL=<disposable emulator> ./gradlew :android:connectedDebugAndroidTest`.

**On-device server** (`android-host/`). `OnDeviceServer` runs `:core` inside the Android app on `127.0.0.1`, so plugins work without a desktop ("This device"; see [docs/ON-DEVICE.md](docs/ON-DEVICE.md)). It loads `.cs3` plugins as they are, reads the files of "Local" from folders picked in Android's picker (`PickedFolders`), uses a bundled SQLite, and refuses every request without the token made at start. `:core:animalsnifferMain` checks that `:core` stays within Android 8's Java. Device tests: `ANDROID_SERIAL=<disposable emulator> ./gradlew :android-host:connectedDebugAndroidTest`.

**Browser extension** (`extension/`). WXT + Svelte 5 + Lucide, MV3 for Chrome and Firefox. It matches pages to providers by `mainUrl` host (the newest `installedAt` wins on a shared host), opens `/title?provider=…&url=…` on the server, or starts playback through `POST /api/play-title` (which picks the movie or next-up episode via `NextUp` in `shared/`). It signs in with the device-code flow (`?client=extension` returns a Bearer token) and makes every request from the background script. `Auth.isExtension` lets extension origins through the Origin check only with a Bearer token or on the device sign-in endpoints. It imports API types from `web/src/lib/types.ts` through the `$shared` alias. Design in [docs/EXTENSION.md](docs/EXTENSION.md).

**mpv** (`mpv/cloudstream.lua`, `cloudstream.conf`) is bundled into the server jar and connects the player back to the server (OSD, pickers, skip prompts, episode switching).

## Docker

`Dockerfile` builds a headless image (no mpv, Chromium for browser-gated plugins); config seeds from `docker/config.toml`. `.github/workflows/docker.yml` publishes on `main` pushes and `server-v*` tags.
