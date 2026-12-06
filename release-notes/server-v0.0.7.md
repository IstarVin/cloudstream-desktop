# Server 0.0.7

## Added

- Added number-matching QR and code-based device approval for local sign-in.
- Added QR sign-in links in server terminal output, including Docker logs when supported.
- Added pending-device prompts and approval controls to the web and Android clients.
- Split server settings into focused browser, content, devices, playback, plugin, and priority sections.
- Added configurable browser host allowlisting for DNS rebinding protection.

## Fixed

- Wrong sign-in code choices and declined requests are now consumed, with short cooldowns to stop repeated approval attempts.
- Replaced upstream documents and scripts through the stream proxy with a safe, non-executable response type.
- Replaced expired or superseded stream sets without breaking active player sessions.

## Upgrade

- Docker deployments may set `CLOUDSTREAM_ALLOWED_HOSTS` for additional LAN, Tailscale, or public hostnames. Hostnames not in the allowlist are rejected; `localhost`, the server IP, and configured public origins remain supported.
