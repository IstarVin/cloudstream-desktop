# Cloudstream Hub

**Optional.** A Cloudflare Worker you host yourself, through which your Cloudstream servers share their history, watched episodes, library, plugin repos, plugins and their settings, source profiles and playback settings. How that works: [docs/SYNC.md](../docs/SYNC.md).

It doesn't sign devices in: every server does that itself ([docs/authentication.md](../docs/authentication.md)). The hub has an owner account of its own, which only opens its portal, where you make an API key for each server.

One Durable Object keeps the owner's salted password hash, hashed API keys and portal sessions, and rate limits. Another keeps what the servers share.

## Layout

The Worker is `src/index.ts`, with the store for sync in `src/sync.ts`. The portal is a Svelte 5 app in `web/`, built by Vite+ (`vp build`) into `dist/` and served by the Worker through its static-assets binding, so the same security headers and CSP apply. It follows the app's design system ([DESIGN.md](../DESIGN.md)): the tokens and shared classes in `web/src/app.css`, and `ConfirmDialog`, are copies from the app's `web/`, so carry changes over.

## Deploy

Use Node 22 or newer, pnpm, and a Cloudflare account with Workers Paid enabled. The password hashing work needs more CPU than the Free plan's per-request budget.

```sh
cd hub
pnpm install
npx wrangler login
pnpm run deploy
npx wrangler secret put OWNER_USERNAME
npx wrangler secret put OWNER_PASSWORD
```

Enter an owner username and a unique password of at least 12 characters. Until both are set, the hub answers "Owner account has not been configured".

Open the deployed HTTPS URL and sign in once to initialize the account. The secrets are read only when the account does not exist; changing them later does not overwrite credentials saved on the site. Use **Account → Username and password → Change** to change either, which also signs other browsers out of the portal. Servers stay connected.

The Worker is named `cloudstream-hub` in `wrangler.jsonc`. Don't change that name on a Worker you use: another name creates a second, empty Worker.

## Connect your servers

1. In the portal, choose **Add a server** to make an API key. It is shown once; the hub keeps only its hash. Make one for each server.
2. On that server, open **Settings → Sync** and enter the hub's address and the key. Connect the server whose data you want everywhere first: it fills the empty hub, and the others are asked whether to take that data or merge.

Instead of entering them, you can set `CLOUDSTREAM_SYNC_URL` and `CLOUDSTREAM_SYNC_KEY` before starting the server; how to join is still chosen in Settings. For Docker Compose, put them in the repository's `.env` ([`.env.example`](../.env.example)).

Make keys only for servers you trust. With a key, a server can add repos and turn on plugins on every other connected server, which is running code there. **Remove** revokes a key at once; what that server shared stays.

## From `cloudstream-auth` (formerly `auth-worker/`)

Until server 1.1 this Worker was named `cloudstream-auth` and could also sign devices in for several servers. That is gone, and the new name makes it another Worker, with a new address and no data. To move:

1. Deploy it as above and connect each server again, the one with the data you want first. The servers have all their data themselves, so nothing is lost.
2. Remove `CLOUDSTREAM_AUTH_URL` and `CLOUDSTREAM_AUTH_SECRET` from servers that had them; they do nothing any more. Such a server signs every device out once, when it is updated, and logs a link to sign in again.
3. Delete the old Worker when no server uses it: `npx wrangler delete --name cloudstream-auth`. Servers up to 1.1 that sign in through it stop working then, so update those first.

## Local checks

```sh
pnpm run check
pnpm test    # builds the portal, then runs the Worker tests (test/owner.test.ts hashes real passwords and takes a minute)
pnpm exec wrangler deploy --dry-run
```

The tests run in Cloudflare's local Workers runtime. To run the portal locally, copy `.dev.vars.example` to `.dev.vars`, replace its example values, and run `pnpm run build && pnpm run dev:worker`. For portal hot reload, run `pnpm run dev` (Vite+, proxies `/api` to the Worker on port 8787). The portal cookie is Secure; use HTTPS for a browser session.

## Operations

Once the account is initialized, the first username and password can be removed with `npx wrangler secret delete OWNER_USERNAME` and `npx wrangler secret delete OWNER_PASSWORD`. Keep the account password in your password manager: there is no way to recover it other than deploying a new hub and connecting the servers again.

Without the hub, servers work as usual and send their changes when it is back.

## Portal API

JSON requests and responses of at most 4 KiB. Errors are `{error}`. POSTs must come from the portal's own origin. A hashed, random HttpOnly Secure SameSite=Strict cookie identifies a 12-hour session. The servers' `/api/server/sync` is described in [SYNC.md](../docs/SYNC.md#how-it-works).

| Endpoint | Request / response |
| --- | --- |
| POST /api/login | `{username,password}` → `{username}` and the cookie; 5 attempts per address in 15 minutes |
| POST /api/logout | → `{ok}` |
| GET /api/account | `{username}` |
| POST /api/account | `{username,password,currentPassword}` → `{username}`; ends every other session |
| GET /api/keys | `{keys:[{id,name,createdAt,lastUsedAt,serverName}]}`, oldest first; `lastUsedAt` is to within ten minutes, and 0 for a key never used; `serverName` is what the server last called itself |
| POST /api/keys/create | `{name}` (1–100 characters) → `{key,secret}`; `secret` is the API key, `csk_` and 64 hex digits, and is never shown again; 409 when there are 50 |
| POST /api/keys/revoke | `{id}` → `{ok}`, also when it is already gone |
