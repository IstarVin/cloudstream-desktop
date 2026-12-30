# Cloudstream Hub

**Optional.** Cloudstream servers sign devices in by themselves by default. Deploy this Worker only if you want one account, one set of credentials and one global sign-out shared by several servers. Pointing a server at it (or away from it) signs every device on that server out.

One central Worker handles the owner account, API keys for your servers, device approvals, and account-wide sign-out. A SQLite-backed Durable Object stores the salted password hash, hashed API keys and portal sessions, rate limits, and temporary device grants. There is no registration.

It also keeps what your servers share, in a Durable Object of its own. The servers' side of that is still being built: [docs/SYNC.md](../docs/SYNC.md).

This folder used to be `auth-worker/`. The Worker itself is still named `cloudstream-auth` in `wrangler.jsonc`, so deploying from here updates an existing one and keeps its URL and account. Don't change that name on a Worker you use: another name creates a second, empty Worker.

## Layout

The Worker is `src/index.ts`, with the store for [sync](../docs/SYNC.md) in `src/sync.ts`. The portal is a Svelte 5 app in `web/`, built by Vite+ (`vp build`) into `dist/` and served by the Worker through its static-assets binding, so the same security headers and CSP apply. It follows the app's design system ([DESIGN.md](../DESIGN.md)): the tokens and shared classes in `web/src/app.css`, and `CodeField` and `ConfirmDialog`, are copies from the app's `web/`, so carry changes over.

## Deploy

Use Node 22 or newer, pnpm, and a Cloudflare account with Workers Paid enabled. The password hashing work needs more CPU than the Free plan's per-request budget. The checked-in Wrangler configuration allows up to 30 seconds of CPU; normal requests should take far less.

```sh
cd hub
pnpm install
npx wrangler login
npx wrangler secret put OWNER_USERNAME
npx wrangler secret put OWNER_PASSWORD
pnpm run deploy
```

Enter an owner username and a unique password of at least 12 characters.

Open the deployed HTTPS URL and sign in once to initialize the account. The bootstrap secrets are read only when the account does not exist; changing them later does not overwrite credentials saved on the site. Use **Account → Username and password → Change** to change either. Changes sign out devices on all configured servers within one minute. **Sign out all** does the same without changing credentials.

## API keys

Open **Servers** in the portal and choose **Add a server** to make an API key. It is shown once; the Worker keeps only its hash. Make one for each server, and only for servers you trust: with a key, a server can verify owner passwords and request approvals for this account.

**Remove** revokes a key at once, so no new device can sign in on that server. Devices already signed in there can go on for up to 24 hours, as in an outage. Changing the owner's credentials and **Sign out all** don't revoke keys.

**From before API keys:** servers that share `SERVER_SECRET` keep working. To move one over, make a key for it, put it in `CLOUDSTREAM_AUTH_SECRET` and restart the server; nobody has to sign in again. When all have their own, run `npx wrangler secret delete SERVER_SECRET`.

## Configure each server

```sh
export CLOUDSTREAM_AUTH_URL=https://cloudstream-auth.YOUR-SUBDOMAIN.workers.dev
export CLOUDSTREAM_AUTH_SECRET='csk_the-api-key-of-this-server'
export CLOUDSTREAM_SERVER_NAME='Home server'
# For an HTTPS reverse proxy terminating TLS:
export CLOUDSTREAM_PUBLIC_ORIGIN=https://cloudstream.example.com
```

`CLOUDSTREAM_PUBLIC_ORIGIN` is optional for a trusted HTTP LAN or direct HTTPS. Set it for TLS termination so browser cookies are Secure and Origin checks use the public address. Forward WebSocket upgrades and preserve the original Host; arbitrary forwarded headers are not trusted. All clients, including the local desktop browser, require sign-in. With `CLOUDSTREAM_AUTH_URL` set but no key, the server stays locked and shows setup instructions; unset both to go back to local sign-in.

For Docker Compose, put the values in the repository's `.env` using `.env.example` as a template. Restart the server after setting them. For `docker run`, pass them using `--env-file .env`.

Devices get a six-character code valid for five minutes, a private polling secret, and an activation URL. After signing in at that URL, enter the code, check the server/device names, then approve. TV defaults to this flow. Direct username/password entry is available on HTTPS and localhost server connections. A trusted HTTP LAN uses device-code sign-in; the password is entered only on the Worker's HTTPS site.

Sessions last 30 days. Web uses a host-only HttpOnly cookie; Android uses a bearer token encrypted by Android Keystore on disk. The server keeps only token hashes. Web **Settings → Devices and sign-in** can revoke individual sessions or every session on that server. Sign out from Android settings to revoke the Android session (if the server is reachable).

## Sync between servers

Servers can share the history, watched episodes, library, plugin repos, plugins, source profiles and playback settings, whichever way they sign devices in. In **Settings → Sync** of a server, enter the Worker's address and an API key of its own. Connect the server whose data you want everywhere first: it fills the empty hub, and the others are asked whether to take that data or merge. Or set `CLOUDSTREAM_SYNC_URL` and `CLOUDSTREAM_SYNC_KEY` before starting it; how to join is still chosen in Settings. See [docs/SYNC.md](../docs/SYNC.md).

## Local checks

```sh
pnpm run check
pnpm test    # builds the portal, then runs the Worker tests (test/auth.test.ts hashes real passwords and takes a minute)
pnpm exec wrangler deploy --dry-run
```

The tests run in Cloudflare's local Workers runtime and exercise approval, replay prevention, expiry, server binding, rejection, credential changes, API keys, and rate limits. To manually run the portal locally, copy `.dev.vars.example` to `.dev.vars`, replace its example values, and run `pnpm run build && pnpm run dev:worker`. For portal hot reload, run `pnpm run dev` (Vite+, proxies `/api` to the Worker on port 8787). The portal cookie is Secure; use HTTPS for a browser session. Production server configuration deliberately requires an HTTPS Worker origin.

## Operations

Back up the server data volume: it contains the server identity and hashed sessions. Copying a data volume also copies its sessions and server identity, so do not share it between separate servers. Existing shared pairing tokens and QR links are no longer accepted after upgrading; every client must sign in again.

Once initialized, bootstrap username/password secrets can be removed with `wrangler secret delete OWNER_USERNAME` and `wrangler secret delete OWNER_PASSWORD`. This reduces retained copies of the initial password. Keep the account password in your password manager. If every portal session and the password are lost, recovery requires an operator migration of the owner record with an incremented epoch, or a fresh Durable Object namespace **and deletion of `sessions.json` on every server before restarting**. Resetting the owner epoch to an old value while keeping server sessions can revive revoked credentials.

A server in Worker mode needs the Worker for sign-in and periodic account-epoch checks. Servers recheck at most every 60 seconds; during a Worker outage they keep trusting the last verified epoch for up to 24 hours, then return 503. A server restarted during an outage returns 503 until it reaches the Worker again. Individual revocation takes effect on subsequent server requests; already-open streams and WebSocket connections are not forcibly closed.

The complete request and error contract is in [docs/authentication.md](../docs/authentication.md).
