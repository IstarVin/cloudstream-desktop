<div align="center">

<img src="packaging/cloudstream-desktop.svg" width="88" alt="">

# Cloudstream Desktop

Run Cloudstream plugins on your own server, browse from any device,<br>
and watch in mpv, your browser, or the Android app.

[![CI](https://github.com/IstarVin/cloudstream-desktop/actions/workflows/ci.yml/badge.svg)](https://github.com/IstarVin/cloudstream-desktop/actions/workflows/ci.yml)
[![Docker](https://github.com/IstarVin/cloudstream-desktop/actions/workflows/docker.yml/badge.svg)](https://github.com/IstarVin/cloudstream-desktop/actions/workflows/docker.yml)
[![Server release](https://img.shields.io/github/v/release/IstarVin/cloudstream-desktop?filter=server-v*&label=server)](https://github.com/IstarVin/cloudstream-desktop/releases)
[![Android release](https://img.shields.io/github/v/release/IstarVin/cloudstream-desktop?filter=android-v*&label=android)](https://github.com/IstarVin/cloudstream-desktop/releases)
[![License: MIT](https://img.shields.io/github/license/IstarVin/cloudstream-desktop)](LICENSE)

[Quick start](#quick-start) · [Connect your devices](#connect-your-devices) ·
[Configuration](#configuration) · [Troubleshooting](#troubleshooting) ·
[Development](#development)

</div>

One server runs the plugins and keeps your library, history, and watch progress in one place.
Desktops, phones, tablets, and Android TV all connect to it, so you can stop on one device and
continue on another. The Android app can also run plugins itself, when the server is off or you have none.

The server comes with no content of its own. Everything you browse comes from the plugins you turn on.

## Features

**Browse and keep track**
- Provider home pages, and search across providers with results arriving as they load.
- [Your own movies and shows](#your-own-files) from folders on the server, with details from TMDB.
- Continue watching, which moves on to the next episode when you finish one.
- Watching, Planned, Completed, and Dropped lists, with history and watched episodes.
- Titles open in the subbed or dubbed version you watched last.
- History, library, plugins and source profiles [in step between servers](docs/SYNC.md), through a [Cloudflare Worker you host yourself](hub/README.md).

**Play**
- Auto-play picks a good source while others are still loading, and moves on to another if one fails.
- Editable [source profiles](docs/SOURCE_PROFILES.md) rank links by source, quality, and keywords.
- Styled ASS subtitles, audio and subtitle selection, and automatic next episode.
- Subtitles out of step? Under **Audio & subs → Sync**, tap the line you hear, or nudge them earlier or later (web and Android).
- Prompts or automatic skips for anime openings and endings, where AniSkip has timings.

**Use every screen**
- Send playback to mpv on the server, an open browser tab, or an Android phone or TV, and control it from there.
- Download episodes and movies [on the server](#downloads), with a queue that survives restarts.
- Open or play a title straight from a provider's own site with the [browser extension](extension/README.md).

**Run plugins**
- Install from published Cloudstream repositories, with automatic updates and rollback.
- Handle Cloudflare checks and sites that need a real browser through Chromium.

### Players

| Client | Plays with | Good to know |
| --- | --- | --- |
| Desktop | mpv on the server's computer | On-screen source and subtitle pickers, optional [uosc](https://github.com/tomasklaen/uosc) menus |
| Web or installed web app | The browser | HLS and DASH; supported formats depend on the browser |
| Android phone or tablet | ExoPlayer on the device | Gestures for seeking, brightness, volume, speed, and zoom |
| Android TV | ExoPlayer on the TV | Made for a remote: D-pad navigation and media keys |

The desktop and web players need the server to be running and reachable. The Android app can do
[without one](#without-a-server).

## Quick start

1. Install the server, [with Docker](#docker) or [from source](#from-source).
2. [Sign in](#first-sign-in) with the link in the server's log.
3. [Turn on some plugins](#turn-on-plugins).

| | Docker | From source |
| --- | --- | --- |
| Best for | A NAS or home server | The computer you watch on |
| Plays in mpv | No, use a browser or Android | Yes |
| Includes the browser and download tools | Yes | No, install them yourself |

### Docker

Published images are for amd64.

```bash
mkdir -p ~/Downloads/Cloudstream
docker run -d --name cloudstream --restart unless-stopped \
  -p 6969:6969 \
  -e TZ=Asia/Manila \
  -v cs-config:/config -v cs-data:/data \
  -v ~/Downloads/Cloudstream:/downloads \
  ghcr.io/istarvin/cloudstream-desktop:latest
docker logs cloudstream    # shows the sign-in link
```

- **Set `TZ` to your own timezone.** Cloudflare compares it with your IP address's location, and the
  default (UTC) makes some sites reject the server's browser.
- **The downloads folder must be writable for uid 1000.** If the log warns that it isn't, run
  `sudo chown 1000 ~/Downloads/Cloudstream`.

To watch [movies and shows you already have](#your-own-files), add their folder to the command, read-only:
`-v ~/Videos:/media:ro`.

`latest` follows the main branch. To stay on a release, use its version as the tag, such as
`ghcr.io/istarvin/cloudstream-desktop:0.1.0`.

<details>
<summary><b>Docker Compose, other architectures, and build options</b></summary>

[`docker-compose.yml`](docker-compose.yml) builds the image from a checkout, which also works on
architectures without a published image:

```bash
git clone https://github.com/IstarVin/cloudstream-desktop.git
cd cloudstream-desktop
cp .env.example .env    # set TZ and the server's name
docker compose up -d --build
docker compose logs -f cloudstream
```

Downloads go to a Docker volume. To get at the files directly, point the `/downloads` entry in
`docker-compose.yml` at a host folder.

Compose passes on only the variables listed under `environment:` in that file. Add
`CLOUDSTREAM_ALLOWED_HOSTS` or `JAVA_OPTS` there if you need them.

The image uses Google Chrome on amd64 and Debian's Chromium elsewhere. For Chromium on amd64 too,
build with `docker build --build-arg BROWSER=chromium -t cloudstream-desktop .`

</details>

### From source

The mpv integration and the installer are made for Linux. You need:

- **Git**, **JDK 17 or newer**, **Node.js 26**, and **pnpm 12.16.1**
- **mpv 0.39 or newer** to play on this computer

Optional, for more features:

- **Chromium or Google Chrome** for providers that need a browser
- **yt-dlp**, **aria2c**, and **ffmpeg** for downloads; ffmpeg also converts Dolby and DTS sound for browsers

```bash
git clone https://github.com/IstarVin/cloudstream-desktop.git
cd cloudstream-desktop
npm install -g pnpm@12.16.1
(cd web && pnpm install --frozen-lockfile)
export PATH="$PWD/web/node_modules/.bin:$PATH"    # provides vp, which the build uses
./gradlew :server:run
```

The server runs at **http://127.0.0.1:6969** until you stop it.

To install it as a systemd user service with a desktop launcher instead, run this in the same terminal:

```bash
packaging/install.sh
```

`packaging/install.sh --uninstall` removes it again and keeps your data and settings.

### First sign-in

Every device signs in, including a browser on the server's own computer. While nobody is signed in
and no password is set, the server prints a one-time link in [its log](#troubleshooting) when it starts:

```text
http://127.0.0.1:6969/#claim=…
```

Open it within an hour. From another device, use the link with the server's LAN address if one is
shown; otherwise replace `127.0.0.1` with that address. In a terminal, the server may also show a QR
code for your phone. Restart the server if you need a new link.

### Turn on plugins

Plugins start turned off. Open **Settings → Plugins**, choose a repository, and turn on the plugins you
want. You can add other repositories there by their `repo.json` or `plugins.json` URL.

Then pick a source on Home, or search for a title and play it.

Plugins are written for Android, and not every one works on a desktop JVM. **Settings → Plugins** shows
the status of each and any error from loading it.

### Updating

Back up your [data](#data-locations) first if you may want to go back: a new version can upgrade the
database, and older servers can't open it afterwards.

- **Docker:** run `docker pull ghcr.io/istarvin/cloudstream-desktop:latest` and `docker rm -f cloudstream`,
  then the `docker run` command again. The volumes keep your data.
- **Compose:** `git pull && docker compose up -d --build`
- **From source:** `git pull`, then `packaging/install.sh` or `./gradlew :server:run` again, with `PATH` set as above.

## Connect your devices

### Sign in another device

1. Open the server's address on the new device, such as `http://192.168.1.10:6969`. It shows a six-character code.
2. On a device that is already signed in, approve the request when it appears. You can also open
   **Sign in another device** in **Settings → Devices and sign-in** (**Servers and sign-in** on Android) and enter the code.

Check the device's name and address before you approve. The new device then signs in by itself and stays
signed in for 30 days. You can sign out any device from the web settings.

A password is optional. Set one under **Settings → Devices and sign-in** to sign in without another
device. It is accepted only over HTTPS or on the server's own computer, and saving it signs out every
other device.

### Android and Android TV

Download the APK from the newest **Android** entry on the
[releases page](https://github.com/IstarVin/cloudstream-desktop/releases) and open it on a device with
Android 8.0 or newer. Enter the server's address and sign in as above.

- **Updates:** the app looks for a new version once a day when you open it, and asks before downloading and
  installing it. **Settings → App updates** checks right away and shows what changed.
- **Several servers:** **Settings → Servers and sign-in → Add a server**. A button on Home then switches
  between them. Each server keeps its own library and history.
- **TV remote:** Select, Up, or Down shows the player's controls, and Left or Right seeks while they are
  hidden. Select accepts an **Up next** or **Skip** prompt, and Back dismisses it.

#### Without a server

Choose **Use without a server** when you first open the app, or **This device** under **Switch server**. Plugins
then run on the phone or TV: add a repository, turn on the plugins you want, and browse and watch as usual.

- **When your server can't be reached,** the app offers to use the device instead. It keeps a copy of the server's
  repositories, enabled plugins, and playback settings, so the first switch sets the device up the same way.
- **Plugin settings can hold logins,** so they are only copied after you turn on **Copy plugin settings too**.
- **History and the library are separate.** What you watch on the device doesn't appear on the server.
- **Downloads** are saved on the device and play without a connection. They wait for Wi-Fi unless you turn that off
  under **Settings → Downloads**. Uninstalling the app deletes them; **Save to Downloads** makes a copy that stays.
  To keep them all, or to put them on an SD card or a USB drive, pick a **Download folder** there: finished downloads
  are then moved to it.
- **Not available:** casting, and playing in mpv.

### Web app

You can install the web UI so that it opens in its own window:

- **Chrome or Edge on a computer:** the install icon in the address bar
- **Chrome on Android:** **Install app** or **Add to Home screen** in the menu
- **Safari on iPhone or iPad:** **Share → Add to Home Screen**

Browsers allow this only over HTTPS or on `localhost`. A plain `http://192.168.…` address works for
browsing and playing, but can't be installed.

### Browser extension

The extension for Chrome and Firefox adds **Open in Cloudstream** and **Play on** to provider sites.
Get it from the newest **Browser extension** entry on the
[releases page](https://github.com/IstarVin/cloudstream-desktop/releases) and follow its
[install steps](extension/README.md#install).

### Access from outside your home

Put the server behind HTTPS. Plain HTTP is suitable only on a network you trust.

- Set `CLOUDSTREAM_PUBLIC_ORIGIN` to the public address, such as `https://cloudstream.example.com`.
- Have the reverse proxy forward WebSocket upgrades and the original host
  (nginx: `proxy_set_header Host $host;`).
- Browsers can reach the server by IP address, `localhost`, its host name, or the public address. List any
  other name, such as a Tailscale name, in `CLOUDSTREAM_ALLOWED_HOSTS`.

The [authentication contract](docs/authentication.md) describes sessions, limits, and the sign-in API.

## Configuration

Most options are in **Settings**. The rest are in `config.toml`, which the first start creates; restart the
server after editing it. Settings marked `(UI)` in the file are only defaults: once you change one in
Settings, that value wins.

These are the options people change most. The full lists, with comments, are the
[desktop defaults](server/src/main/resources/default-config.toml) and the
[Docker defaults](docker/config.toml).

| Setting | Default | Purpose |
| --- | --- | --- |
| `bind` | `"0.0.0.0:6969"` | Address and port. Use `"127.0.0.1:6969"` to allow only this computer |
| `mpv.enabled` | `true` (Docker: `false`) | Whether the server may start mpv |
| `mpv.path` | `"mpv"` | Program name or full path |
| `chromium.path` | `"chromium"` | Browser for providers that need one |
| `chromium.mode` | `"headless"` | `headless`, `xvfb` (needs Xvfb), or `headed` (a visible window) |
| `chromium.auto_click` | `true` | Tick a Cloudflare checkbox that doesn't pass by itself |
| `network.max_requests_per_host` | `2` | Parallel plugin requests to one site |
| `local.roots` | Your home folder and where drives are mounted (Docker: `/media`, `/downloads`) | Folders that may be added in **Settings → Local files**, with everything in them |
| `downloads.enabled` | `true` | Allow downloads on the server |
| `downloads.path` | Your downloads folder + `/Cloudstream` (Docker: `/downloads`) | Where downloads are saved |
| `downloads.yt_dlp_path`, `downloads.aria2c_path`, `downloads.ffmpeg_path` | `"yt-dlp"`, `"aria2c"`, `"ffmpeg"` | Program names or full paths. `ffprobe` must be beside `ffmpeg` |

The plugin source (published repositories or a local checkout) and extra mpv options can be changed only
from the server's own computer.

### Environment variables

| Variable | Purpose |
| --- | --- |
| `CLOUDSTREAM_SERVER_NAME` | Name shown when you approve a device; the default is the host name |
| `CLOUDSTREAM_PUBLIC_ORIGIN` | Public HTTPS address behind a reverse proxy |
| `CLOUDSTREAM_ALLOWED_HOSTS` | More host names browsers may use, separated by commas; `*.example.com` allows subdomains |
| `CLOUDSTREAM_DOWNLOAD_DIR` | Default downloads folder when `downloads.path` isn't set |
| `CLOUDSTREAM_SYNC_URL`, `CLOUDSTREAM_SYNC_KEY` | Share the history, library, plugins and more with other servers through the [hub](hub/README.md), instead of connecting in Settings → Sync |
| `TZ` | Docker: timezone, which should match your location |
| `LANGUAGE` | Docker: the browser's language, `en_US:en` by default |
| `JAVA_OPTS` | Docker: replaces the default memory limit, `-Xmx1g` |

### Data locations

| Content | Desktop | Docker |
| --- | --- | --- |
| Configuration | `~/.config/cloudstream-desktop/config.toml` | `/config/cloudstream-desktop/config.toml` |
| Database, plugins, browser profile, sessions | `~/.local/share/cloudstream-desktop/` | `/data/cloudstream-desktop/` |
| Downloads | `~/Downloads/Cloudstream/` | `/downloads/` |

Desktop paths follow `XDG_CONFIG_HOME`, `XDG_DATA_HOME`, and your XDG downloads folder. Stop the server
before you copy the configuration and data for a backup.

### Source priority

A link's priority is its source score plus its quality score, with extra points for keywords you choose.
With auto-play on, a link that reaches **10** starts at once; otherwise the best one starts when all have
loaded. Edit the profiles in **Settings → Source priority** or in the **Sources** sheet. See
[Source profiles](docs/SOURCE_PROFILES.md) for the details.

### Downloads

- Downloads are saved on the server, with subtitles in your language beside the video.
- They rank links with their own profile, chosen in **Settings → Downloads**. To download one particular
  link, hold the download button (or right-click it on the web) and choose a source. A movie's download button
  offers it on a press, and on Android so does holding an episode.
- Plain video files and HLS without DRM can be downloaded. Live streams can't.
- After a network, site, or disk problem, a download tries again after 1, 3, 10, 30, and 60 minutes. It
  fails only when none of those tries gets any further.
- Unfinished files stay in hidden `.cs-<number>` folders, so a media library sees only complete videos.

### Your own files

Add folders in **Settings → Local files**. Their movies and shows make up the source **Local**, which you pick on Home
like any other, with a section for each folder. Files are only read, never renamed or moved. They are the folders of the
server, whichever device you add them from; in the Android app on **This device** they are the phone's own.

- Names such as `Heat (1995).mkv` and `Dark/Season 1/Dark S01E02.mkv` work best. An id in the name settles which title it
  is: `Solaris {tmdb-593}.mkv`.
- Posters, descriptions and episode names come from [TMDB](https://www.themoviedb.org). There is nothing to set up, but
  you can enter an API key of your own there ([free](https://www.themoviedb.org/settings/api)). When TMDB takes no key
  or can't be reached, the names of your titles go to `db.wecollege.net`, a third party's mirror of it. What can't be
  told apart is listed under **Titles to check**.
- Subtitle files beside a video are offered with it. mpv and the Android app play nearly every format; a browser plays
  only those it knows.
- New files are found at the start and every six hours, or with **Look for changes**.

This product uses the TMDB API but is not endorsed or certified by TMDB.

## Troubleshooting

| Problem | What to try |
| --- | --- |
| Nobody is signed in, and the sign-in link has expired | Restart the server and open the new link from its log |
| A phone or TV can't connect | Use the server's LAN address. Check `bind`, and that the firewall allows TCP 6969 |
| A browser is refused when you use a host name | Add the name to `CLOUDSTREAM_ALLOWED_HOSTS` |
| Home is empty | Turn on a plugin in **Settings → Plugins** |
| A plugin doesn't load | Read its error in **Settings → Plugins**. If the log says `No Android SDK found`, set `android.sdk_path` in `config.toml` |
| A provider finds no links | Check that Chromium is installed, and use the **Solve** banner when it appears |
| Cloudflare sites fail in Docker | Set `TZ` to your own timezone |
| A video doesn't play in the browser | Try another source, or play it in mpv or on Android. Browsers support fewer formats |
| There is no sound in the browser | Install `ffmpeg` and `ffprobe` on the server; browsers can't play Dolby or DTS |
| Downloads fail in Docker | Make the mounted folder writable for uid 1000 |
| A change in `config.toml` has no effect | Restart the server. If the setting is marked `(UI)`, change it in Settings |
| The browser doesn't offer to install the web app | Use HTTPS, or `localhost` on the server's computer |
| Gradle can't find `vp` | Install the web dependencies and set `PATH` as shown in [From source](#from-source) |
| Gradle can't find the `android` project | Set `ANDROID_HOME`, or `sdk.dir` in `local.properties` |

To check that the server responds, run `curl --fail http://127.0.0.1:6969/api/auth/status`.

Where to find the logs:

- **Docker:** `docker logs -f cloudstream`
- **Compose:** `docker compose logs -f cloudstream`
- **systemd:** `journalctl --user -u cloudstream-desktop -f`

## Development

Set up the project as described in [From source](#from-source), then run commands from the repository root.

| Task | Command |
| --- | --- |
| Web UI with hot reload | `cd web && vp dev` (needs a running server) |
| Web checks and tests | `cd web && vp check && vpr check && vp test` |
| Server and shared tests | `./gradlew :shared:test :core:test :server:test` (Chromium tests are skipped without Chromium) |
| Try one plugin from the command line | `./gradlew :server:run --args="spike Dulo dune"` |
| Android build, tests, and lint | `./gradlew :android:assembleDebug :android:testDebugUnitTest :android:lintDebug` |
| Android TV UI tests | `ANDROID_SERIAL=emulator-5556 ./gradlew :android:connectedDebugAndroidTest` |
| Browser extension with hot reload | `cd extension && pnpm install && pnpm dev` (or `pnpm dev:firefox`) |
| Browser extension checks | `cd extension && pnpm format:check && pnpm lint && pnpm check && pnpm test` |
| Hub Worker checks | `cd hub && pnpm install && pnpm check && pnpm test` |
| Release tooling tests | `python3 -m unittest discover -s scripts -p 'test_*.py' -v` |

**Android** is part of the Gradle build only when an SDK is found, so you can work on the server without
one. The debug APK is written to `android/build/outputs/apk/debug/android-debug.apk`. Run the TV tests on a
disposable emulator, not on your own device.

**Plugins:** to work on your own, set `plugins.dev_path` in `config.toml` to your extensions checkout and
`plugins.source` to `"dev"`. The checkout needs an Android SDK in its `local.properties`.
**Settings → Plugins → Rebuild** builds it, and the server reloads a plugin when its jar changes.

**Debug flags** for the server's JVM: `-Dcs.debug.failSources="Dulo Pickle,…"` makes those sources fail, to
test fallback. `-Dcs.debug.webview` logs what the emulated WebViews do.

### Project layout

| Path | Contents |
| --- | --- |
| [`server/`](server/) | Ktor server: plugin runtime, mpv control, downloads, casting, sign-in |
| [`core/`](core/) | What any host of the plugins needs: catalog, links, stream proxy, plugin repos, storage |
| [`shared/`](shared/) | API models and playback rules used by the server and the Android app |
| [`core/`](core/) | What runs plugins and streams, used by the server and the app's own server |
| [`web/`](web/) | SvelteKit web UI, bundled into the server |
| [`android/`](android/) | Compose app for phones, tablets, and TV |
| [`android-host/`](android-host/) | The server inside the Android app, for use [without a desktop](docs/ON-DEVICE.md) |
| [`extension/`](extension/) | Chrome and Firefox extension |
| [`hub/`](hub/) | Optional Cloudflare Worker that keeps servers in sync |
| [`compat/`](compat/) | Stand-ins for the Android and WebView APIs that plugins expect |
| [`mpv/`](mpv/) | mpv script and key bindings |
| [`testdata/`](testdata/) | Test cases shared by the Kotlin and web code |
| [`packaging/`](packaging/), [`docker/`](docker/) | Linux installer and service; container setup |
| [`scripts/`](scripts/), [`release-notes/`](release-notes/) | Release tooling and notes |

More documentation: [project plan](docs/PLAN.md), [design system](DESIGN.md),
[extension design](docs/EXTENSION.md), and [releases](docs/RELEASING.md).

## Contributing

Report bugs and suggest features in [GitHub Issues](https://github.com/IstarVin/cloudstream-desktop/issues).
Include the client, how the server runs, the steps to reproduce the problem, and the relevant log lines.
Remove sign-in links, tokens, and passwords first.

For a pull request, keep the change focused and run the matching checks from the table above. The ranking
rules exist in both Kotlin and TypeScript, so change them together and update the shared cases in `testdata/`.

## License

The source code is under the [MIT License](LICENSE). The server, the Docker image, and the Android app include the
Cloudstream library and others under the GPL-3.0, so those builds are distributed under the
[GPL-3.0](licenses/GPL-3.0.txt) as a whole.

Each build lists its libraries and their licenses: in the Android app under **Settings → App updates**, and in the web app
under **Settings → General**. Plugins have licenses of their own.

Cloudstream Desktop builds on [Cloudstream](https://github.com/recloudstream/cloudstream) and its plugins,
Ktor, SvelteKit, mpv, AndroidX Media3, and libass. The apps include the Inter typeface (SIL Open Font
License) and Lucide icons (ISC License).
