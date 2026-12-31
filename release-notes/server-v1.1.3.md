# Server 1.1.3

## Changed

- **Quality badges on posters** use the usual words, such as 4K, Blu-ray and Cam, and now show in search results and "More like this" too.
- **A title's logo shrinks into the header as you scroll,** in narrow windows and on phones.
- Sync backups stay folded until you open them.
- Plugin lists no longer say how many NSFW plugins are not listed.

Less work while running:

- An idle server collects garbage every 5 minutes instead of every 30 seconds. The 30-second collections were most of the processor time it used.
- While mpv plays, its position goes to other devices once a second instead of four times.
- An open Home page asks the server about 14 times a minute instead of 39.
- With plugins from repos, the server no longer wakes every 2 seconds to look for changes.

## Fixed

- A site that kept refusing the Cloudflare clearance Chromium had just earned no longer starts a new check with every request. Its checks now pause for 2 minutes, doubling up to 32.
- A title's name no longer flashes before its logo loads.

## Known limits

- A site that refuses the clearance may still not load. This release only stops the repeated checks.

## Upgrading

- If you installed with `packaging/install.sh`, run it again from this version to get the 5-minute garbage collection in your systemd service. The Docker image already has it.
