# Releases

Android, server and browser-extension releases use independent versions and tags. Run the commands below from the repository root.

## Preparing and publishing versions

The repository skill [cloudstream-release](../.agents/skills/cloudstream-release/SKILL.md) supports requests such as
“bump Android patch,” “bump server minor,” and “release both: Android patch, server minor.” Bump requests prepare
reviewed release notes, run relevant checks, and commit locally. Release requests additionally push the commit
and tags and verify the publishing workflows. Each component has its own version.

The dependency-free helper can also be used directly from the repository:

```bash
python3 scripts/release.py plan auto --android patch --server minor --extension patch
python3 scripts/release.py prepare auto --android 0.1.0 --server 0.2.0
# Replace the generated TODO with reviewed changes, run checks, and commit each component's notes separately.
# Publish from clean main after the preparation is merged:
python3 scripts/release.py publish auto --android 0.1.0 --server 0.2.0
```

`auto` picks the components that changed since their own last tag (path filters in `COMPONENT_PATHS`; docs,
notes and agent files never count); `android`, `server`, `extension` and `both` (Android and server) force a
target. Each tag points at that
component's latest change (including its own notes commit), not at `HEAD`, so the two tags can differ. Commit
the notes of each component separately to keep them apart.

`plan` prints previous tags, selected versions, and notes paths without changing files. `prepare` creates missing
notes without overwriting existing ones. The default bump is patch; without tags the baseline is `0.0.0`, so use
an exact version if the first release should be `0.1.0`. Fetch origin tags before selecting a version.
Prerelease suffixes are supported; use exact versions to promote or advance prereleases.

`publish` requires exact versions and finished, committed notes. It creates annotated tags and atomically pushes
main and the selected tags (each at its own commit). It rejects existing versions and never overwrites tags. It does not run tests itself;
the skill runs checks before publishing. A failed push can leave local tags; inspect local and remote state before
retrying the same push.

CI runs on main pushes and pull requests, not release tags, so pushing both component tags does not repeat the
same checks. New commits cancel outdated CI runs for the same branch or pull request. Android tags still run
the signed release build, tests, and lint.

Docker skips development builds for main pushes that change only documentation, release notes, or agent guidance.
Server tags always publish a versioned image; when the tagged commit is the current tip of main, that build also
publishes `latest`. Other main changes still publish the development image, and a newer main push cancels an
in-progress main build. A notes-only preparation commit pushed with both tags therefore runs CI once, the Android
release once, and the server Docker release once. If the preparation commit also changes code or version files,
the main push additionally builds a development image before the tag build.

Both release workflows reject missing, empty, or TODO/TBD notes before building. Server release descriptions
include the versioned Docker pull command and image digest. Main Docker builds do not require release notes.

## TMDB key

The "Local" source looks titles up in TMDB with a key that gets into the builds, and does without one too (see
[LOCAL_SOURCE.md](LOCAL_SOURCE.md)). To give the builds a key of their own, register one at
<https://www.themoviedb.org/settings/api> and save it as the repository Actions secret `TMDB_API_KEY`; the Android release and the
Docker image both take it from there. For a build of your own, set the environment variable `TMDB_API_KEY` or pass
`-PtmdbApiKey=…` to Gradle. Anyone can read the key out of a published build.

## Android signing and publishing

The `Android release` workflow builds, tests and lints a signed release APK, then publishes it and `SHA256SUMS`
to a GitHub Release using the matching Markdown file in `release-notes/`. Configure these repository Actions secrets first:

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64-encoded release keystore (`base64 -w0 release.jks` on Linux) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Signing key alias |
| `ANDROID_KEY_PASSWORD` | Signing key password |

Keep the keystore backed up and reuse it for every release so installed apps can receive updates. The workflow
fails if a signing secret is missing; local builds still use the existing debug-key fallback.

Commit finished notes in `release-notes/android-v0.1.0.md`, then push an Android version tag to publish:

```bash
git tag android-v0.1.0
git push origin android-v0.1.0
```

Tags such as `android-v0.2.0-beta.1` create GitHub prereleases. The APK version name comes from the tag and its
version code is the workflow run number; publish versions in increasing order. You can also run the workflow
manually with an existing Android tag, for example to retry a failed build. Creating a release fails if that tag
already has a GitHub Release. Android tags are separate from the Docker workflow's `server-v*` tags.

### Baseline profile

`android/src/main/baseline-prof.txt` lists what the app runs at its start and on its main screens. Every release build has
it, and Android compiles that code ahead instead of interpreting it at first. It needn't be new for each release; record it
again after larger changes to the app or its libraries, with a phone and a TV emulator (Android 14 or newer) running:

```bash
python3 scripts/baseline_profile.py emulator-5554 emulator-5556
```

It takes about four minutes, needs ffmpeg, and removes the release app from those emulators. The app talks to a made-up
server in the script, so no real one is needed.

## Browser extension

The `Browser extension release` workflow runs on `extension-v*` tags. It checks, tests and builds the extension
([`extension/`](../extension/)) for Chrome and Firefox and publishes a GitHub Release with the Chrome zip, the
Firefox add-on and `SHA256SUMS`. The extension version comes from the tag; `extension/package.json` keeps its
development value. Prerelease tags create GitHub prereleases, but browsers only see the numeric part
(`0.2.0-beta.1` installs as `0.2.0`), so don't release a prerelease and its final version to the same Firefox add-on.

Firefox installs only signed add-ons. To sign builds as an unlisted (self-distributed) add-on, create API
credentials at <https://addons.mozilla.org/developers/addon/api/key/> and add them as repository secrets:

| Secret | Value |
| --- | --- |
| `AMO_JWT_ISSUER` | AMO API key (JWT issuer) |
| `AMO_JWT_SECRET` | AMO API secret |

Without them the release still succeeds, with a warning, and attaches an unsigned Firefox zip that only Firefox
Developer Edition or Nightly can install (with `xpinstall.signatures.required` off). Each signed version must be
new to AMO.
