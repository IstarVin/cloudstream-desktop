import { scryptAsync } from "@noble/hashes/scrypt.js";
import { digest, encoder, failed, Failure, field, hex, json, random, readObject } from "./http";
import { MAX_REQUEST, SyncStore } from "./sync";

export { SyncStore };

interface Env {
  OWNER: DurableObjectNamespace;
  SYNC: DurableObjectNamespace;
  ASSETS: Fetcher;
  OWNER_USERNAME?: string;
  OWNER_PASSWORD?: string;
}
interface Account {
  username: string;
  salt: string;
  hash: string;
}
interface PortalSession {
  expires: number;
}
/** What one server signs its requests with, stored under the hash of the key itself. */
interface ApiKey {
  id: string;
  name: string;
  createdAt: number;
  /** 0 until the key is used. Written at most every [KEY_USE_INTERVAL]. */
  lastUsedAt: number;
  /** What the server that used it last calls itself. */
  serverName: string;
}
const KEY = /^csk_[a-f0-9]{64}$/;
const KEY_USE_INTERVAL = 600_000;
const MAX_KEYS = 50;
const COOKIE = "__Host-cs_owner";
function equal(a: string, b: string): boolean {
  const x = encoder.encode(a),
    y = encoder.encode(b);
  let diff = x.length ^ y.length;
  for (let i = 0; i < Math.max(x.length, y.length); i++) diff |= (x[i] ?? 0) ^ (y[i] ?? 0);
  return diff === 0;
}
async function passwordHash(password: string, salt: string): Promise<string> {
  // OWASP's 16 MiB scrypt profile. Serialized in the DO to bound memory and avoid account races.
  return hex(await scryptAsync(password, salt, { N: 2 ** 14, r: 8, p: 5, dkLen: 32 }));
}
function validateCredentials(username: string, password: string) {
  if (!/^[\w.@+-]{1,64}$/.test(username))
    throw new Failure(400, "Use 1–64 letters, numbers, or . @ + - _ for the username.");
  if (password.length < 12 || password.length > 256)
    throw new Failure(400, "Use a password of 12–256 characters.");
}
function cookie(token: string, maxAge = 43200) {
  return `${COOKIE}=${token}; Path=/; HttpOnly; Secure; SameSite=Strict; Max-Age=${maxAge}`;
}
function secure(response: Response): Response {
  const headers = new Headers(response.headers);
  headers.set("Cache-Control", "no-store");
  headers.set("X-Content-Type-Options", "nosniff");
  headers.set("Referrer-Policy", "no-referrer");
  headers.set(
    "Content-Security-Policy",
    "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
  );
  return new Response(response.body, { status: response.status, headers });
}
const SYNC_PATH = "/api/server/sync";
/** Only the Worker itself asks the owner's object for this: other paths than `/api/` never get there from outside. */
const KEY_CHECK = "/key";
/** Checks the API key with the owner's object, then has the request answered by the one that holds the shared data. */
async function sync(request: Request, url: URL, env: Env): Promise<Response> {
  if (request.method !== "POST") throw new Failure(405, "POST required");
  const authorization = request.headers.get("authorization") ?? "";
  // Before reading a large body for anyone.
  if (!KEY.test(authorization.replace(/^Bearer /, "")))
    throw new Failure(401, "Sync needs an API key from the hub's Servers page");
  const { serverId, serverName, ...data } = await readObject(request, MAX_REQUEST);
  field({ serverId }, "serverId", 128);
  const allowed = await env.OWNER.get(env.OWNER.idFromName("owner")).fetch(
    new Request(new URL(KEY_CHECK, url), {
      method: "POST",
      headers: { "content-type": "application/json", authorization },
      body: JSON.stringify({
        serverName: typeof serverName === "string" ? serverName.slice(0, 100) : "",
      }),
    }),
  );
  if (!allowed.ok) return allowed;
  const action = url.pathname.slice(SYNC_PATH.length + 1) || "sync";
  return env.SYNC.get(env.SYNC.idFromName("owner")).fetch(
    new Request(url, { method: "POST", body: JSON.stringify({ action, data }) }),
  );
}
export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    try {
      const url = new URL(request.url);
      if (url.protocol !== "https:" && !["localhost", "127.0.0.1"].includes(url.hostname))
        throw new Failure(400, "HTTPS required");
      if (!url.pathname.startsWith("/api/")) {
        if (request.method !== "GET") throw new Failure(405, "Method not allowed");
        return secure(await env.ASSETS.fetch(request));
      }
      if (url.pathname === SYNC_PATH || url.pathname.startsWith(`${SYNC_PATH}/`))
        return secure(await sync(request, url, env));
      return secure(await env.OWNER.get(env.OWNER.idFromName("owner")).fetch(request));
    } catch (e) {
      return secure(failed(e));
    }
  },
};

/** The owner's account, which only opens the portal, and the API keys of the servers. */
export class Owner {
  constructor(
    private ctx: DurableObjectState,
    private env: Env,
  ) {}
  // Each action completes before the next request.
  async fetch(request: Request): Promise<Response> {
    return this.ctx.blockConcurrencyWhile(async () => {
      try {
        return await this.handle(request);
      } catch (e) {
        return failed(e);
      }
    });
  }
  private async account(): Promise<Account> {
    let account = await this.ctx.storage.get<Account>("account");
    if (!account) {
      const { OWNER_USERNAME: username, OWNER_PASSWORD: password } = this.env;
      if (!username || !password) throw new Failure(503, "Owner account has not been configured");
      validateCredentials(username, password);
      const salt = random();
      account = { username, salt, hash: await passwordHash(password, salt) };
      await this.ctx.storage.put("account", account);
    }
    return account;
  }
  private async limit(key: string, max: number, window = 60_000) {
    const bucket = Math.floor(Date.now() / window);
    const id = `rate:${key}:${bucket}`;
    const old = await this.ctx.storage.get<{ count: number; expires: number }>(id);
    if ((old?.count ?? 0) >= max) throw new Failure(429, "Too many attempts. Try again later.");
    await this.ctx.storage.put(id, {
      count: (old?.count ?? 0) + 1,
      expires: (bucket + 1) * window,
    });
    const alarm = await this.ctx.storage.getAlarm();
    if (alarm === null || alarm > Date.now() + 60_000)
      await this.ctx.storage.setAlarm(Date.now() + 60_000);
  }
  private async prune() {
    const next = (await this.ctx.storage.get<number>("nextPrune")) ?? 0;
    if (next > Date.now()) return;
    let nextExpiration = Infinity;
    for (const prefix of ["rate:", "session:"]) {
      const items = await this.ctx.storage.list<{ expires: number }>({ prefix });
      const keys: string[] = [];
      for (const [key, value] of items) {
        if (value.expires <= Date.now()) keys.push(key);
        else nextExpiration = Math.min(nextExpiration, value.expires);
      }
      if (keys.length) await this.ctx.storage.delete(keys);
    }
    await this.ctx.storage.put("nextPrune", Date.now() + 60_000);
    if (Number.isFinite(nextExpiration))
      await this.ctx.storage.setAlarm(Math.max(Date.now() + 60_000, nextExpiration));
    else await this.ctx.storage.deleteAlarm();
  }
  async alarm() {
    await this.ctx.blockConcurrencyWhile(() => this.prune());
  }
  private async verify(account: Account, username: string, password: string) {
    const hash = await passwordHash(password, account.salt);
    if (!equal(hash, account.hash) || !equal(username, account.username))
      throw new Failure(401, "Incorrect username or password");
  }
  private async session(request: Request): Promise<string> {
    const token = request.headers
      .get("cookie")
      ?.split(";")
      .map((s) => s.trim())
      .find((s) => s.startsWith(`${COOKIE}=`))
      ?.slice(COOKIE.length + 1);
    if (!token || !/^[a-f0-9]{64}$/.test(token)) throw new Failure(401, "Sign in to continue");
    const key = `session:${await digest(token)}`;
    const session = await this.ctx.storage.get<PortalSession>(key);
    if (!session || session.expires <= Date.now()) throw new Failure(401, "Sign in to continue");
    return key;
  }
  private async newSession(): Promise<string> {
    const sessions = await this.ctx.storage.list({ prefix: "session:" });
    if (sessions.size >= 100) await this.ctx.storage.delete(sessions.keys().next().value!);
    const token = random();
    await this.ctx.storage.put(`session:${await digest(token)}`, {
      expires: Date.now() + 43_200_000,
    });
    return cookie(token);
  }
  /** Answers whether the request's API key is good, and notes which server uses it, for the list in the portal. */
  private async checkKey(request: Request): Promise<Response> {
    const token = (request.headers.get("authorization") ?? "").replace(/^Bearer /, "");
    const storageKey = `apikey:${await digest(token)}`;
    const key = KEY.test(token) && (await this.ctx.storage.get<ApiKey>(storageKey));
    if (!key)
      throw new Failure(401, "This API key isn't known here. Make one on the Servers page.");
    const { serverName: said } = (await request.json()) as { serverName: string };
    const serverName = said || key.serverName;
    if (Date.now() - key.lastUsedAt >= KEY_USE_INTERVAL || serverName !== key.serverName)
      await this.ctx.storage.put(storageKey, { ...key, serverName, lastUsedAt: Date.now() });
    return json({ ok: true });
  }
  private async handle(request: Request): Promise<Response> {
    const url = new URL(request.url),
      path = url.pathname;
    if (path === KEY_CHECK) return this.checkKey(request);
    if (request.method !== "GET" && request.method !== "POST")
      throw new Failure(405, "Method not allowed");
    if (
      request.method === "POST" &&
      (request.headers.get("origin") !== url.origin ||
        request.headers.get("sec-fetch-site") === "cross-site")
    )
      throw new Failure(403, "Open this page directly to continue");
    const data = request.method === "POST" ? await readObject(request, 4096) : {};
    await this.prune();
    const account = await this.account();
    const ipHash = await digest(request.headers.get("CF-Connecting-IP") ?? "local");
    if (path === "/api/login") {
      if (request.method !== "POST") throw new Failure(405, "POST required");
      await this.limit(`login:${ipHash}`, 5, 900_000);
      await this.verify(account, field(data, "username", 64), field(data, "password"));
      return json({ username: account.username }, 200, { "set-cookie": await this.newSession() });
    }
    const sessionKey = await this.session(request);
    if (path === "/api/account" && request.method === "GET")
      return json({ username: account.username });
    if (path === "/api/keys" && request.method === "GET") {
      const keys = await this.ctx.storage.list<ApiKey>({ prefix: "apikey:" });
      return json({
        keys: [...keys.values()].sort((a, b) => a.createdAt - b.createdAt),
      });
    }
    if (request.method !== "POST") throw new Failure(405, "POST required");
    if (path === "/api/keys/create") {
      const name = field(data, "name", 100).trim();
      if (!name) throw new Failure(400, "Give the server a name.");
      if ((await this.ctx.storage.list({ prefix: "apikey:" })).size >= MAX_KEYS)
        throw new Failure(409, `There can be ${MAX_KEYS} servers at most. Remove one first.`);
      // Only its hash is kept, so this answer is the one time the key can be read.
      const secret = `csk_${random()}`;
      const key: ApiKey = {
        id: random().slice(0, 16),
        name,
        createdAt: Date.now(),
        lastUsedAt: 0,
        serverName: "",
      };
      await this.ctx.storage.put(`apikey:${await digest(secret)}`, key);
      return json({ key, secret });
    }
    if (path === "/api/keys/revoke") {
      const id = field(data, "id", 16);
      const keys = await this.ctx.storage.list<ApiKey>({ prefix: "apikey:" });
      // Revoking twice is fine: the key is gone either way.
      for (const [storageKey, key] of keys)
        if (key.id === id) await this.ctx.storage.delete(storageKey);
      return json({ ok: true });
    }
    if (path === "/api/logout") {
      await this.ctx.storage.delete(sessionKey);
      return json({ ok: true }, 200, { "set-cookie": cookie("", 0) });
    }
    if (path === "/api/account") {
      await this.limit(`change:${ipHash}`, 5, 900_000);
      await this.verify(account, account.username, field(data, "currentPassword"));
      const username = field(data, "username", 64),
        password = field(data, "password");
      validateCredentials(username, password);
      const salt = random();
      const changed: Account = { username, salt, hash: await passwordHash(password, salt) };
      await this.ctx.storage.put("account", changed);
      const sessions = await this.ctx.storage.list({ prefix: "session:" });
      if (sessions.size) await this.ctx.storage.delete([...sessions.keys()]);
      return json({ username }, 200, { "set-cookie": await this.newSession() });
    }
    throw new Failure(404, "Not found");
  }
}
