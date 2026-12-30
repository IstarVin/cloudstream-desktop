import { runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";

const SELF = exports.default;
const origin = "https://auth.example";
const sharedSecret = "test-service-secret-at-least-32-characters";

interface Key {
  id: string;
  name: string;
  createdAt: number;
  lastUsedAt: number;
  serverName: string;
}

let cookie = "";

function owner<T>(work: (state: DurableObjectState) => Promise<T>): Promise<T> {
  const namespace = (env as any).AUTH;
  return runInDurableObject(namespace.get(namespace.idFromName("owner")), (_instance, state) =>
    work(state),
  );
}
const portal = (path: string, data?: object, session = cookie, source = origin) =>
  SELF.fetch(`${origin}/api/${path}`, {
    method: data ? "POST" : "GET",
    headers: { "content-type": "application/json", origin: source, cookie: session },
    body: data ? JSON.stringify(data) : undefined,
  });
const epoch = (secret: string, data: object = {}) =>
  SELF.fetch(`${origin}/api/server/epoch`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${secret}` },
    body: JSON.stringify({ serverId: "server-a", ...data }),
  });
async function create(name = "Living room"): Promise<{ key: Key; secret: string }> {
  const res = await portal("keys/create", { name });
  expect(res.status).toBe(200);
  return res.json();
}
const list = async (): Promise<{ keys: Key[]; sharedSecret: boolean }> =>
  (await portal("keys")).json();

describe("API keys", () => {
  beforeEach(async () => {
    // The account and session are put in place directly: hashing a password takes seconds here.
    const token = "ab".repeat(32);
    const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(token));
    const hash = Array.from(new Uint8Array(bytes), (b) => b.toString(16).padStart(2, "0")).join("");
    await owner(async (state) => {
      await state.storage.deleteAll();
      await state.storage.deleteAlarm();
      await state.storage.put({
        account: { username: "owner", salt: "", hash: "", epoch: 1 },
        [`session:${hash}`]: { expires: Date.now() + 60_000, epoch: 1 },
      });
    });
    cookie = `__Host-cs_owner=${token}`;
  });

  it("lets a server in with its own key and keeps only the hash", async () => {
    const { key, secret } = await create();
    expect(secret).toMatch(/^csk_[a-f0-9]{64}$/);
    expect(key).toMatchObject({ name: "Living room", lastUsedAt: 0 });
    expect((await epoch(secret)).status).toBe(200);
    const stored = await owner(async (state) => JSON.stringify([...(await state.storage.list())]));
    expect(stored).not.toContain(secret.slice(4));
    expect(JSON.stringify(await list())).not.toContain(secret.slice(4));
  });

  it("refuses unknown keys and still takes the shared secret", async () => {
    expect((await epoch(`csk_${"0".repeat(64)}`)).status).toBe(401);
    expect((await epoch("")).status).toBe(401);
    expect((await epoch(sharedSecret)).status).toBe(200);
    expect((await list()).sharedSecret).toBe(true);
  });

  it("revokes one key without touching the others", async () => {
    const a = await create("A"),
      b = await create("B");
    expect((await portal("keys/revoke", { id: a.key.id })).status).toBe(200);
    expect((await epoch(a.secret)).status).toBe(401);
    expect((await epoch(b.secret)).status).toBe(200);
    expect((await list()).keys.map((k) => k.name)).toEqual(["B"]);
    expect((await portal("keys/revoke", { id: a.key.id })).status).toBe(200);
  });

  it("shows which server uses a key, writing it down only now and then", async () => {
    const { secret } = await create();
    await epoch(secret, { serverName: "Home server" });
    const [first] = (await list()).keys;
    expect(first.serverName).toBe("Home server");
    expect(first.lastUsedAt).toBeGreaterThan(0);
    await epoch(secret, { serverName: "Home server" });
    expect((await list()).keys[0].lastUsedAt).toBe(first.lastUsedAt);
    await epoch(secret, { serverName: "Renamed" });
    expect((await list()).keys[0].serverName).toBe("Renamed");
  });

  it("is only for the signed-in owner on the portal itself", async () => {
    expect((await portal("keys", undefined, "")).status).toBe(401);
    expect((await portal("keys/create", { name: "X" }, "")).status).toBe(401);
    expect((await portal("keys/revoke", { id: "x" }, "")).status).toBe(401);
    expect(
      (await portal("keys/create", { name: "X" }, cookie, "https://evil.example")).status,
    ).toBe(403);
    // A key is no portal session.
    const { secret } = await create();
    const res = await SELF.fetch(`${origin}/api/keys`, {
      headers: { authorization: `Bearer ${secret}` },
    });
    expect(res.status).toBe(401);
  });

  it("checks the name and stops at 50 keys", async () => {
    expect((await portal("keys/create", { name: "   " })).status).toBe(400);
    expect((await portal("keys/create", { name: "x".repeat(101) })).status).toBe(400);
    for (let i = 0; i < 50; i++) await create(`Server ${i}`);
    expect((await portal("keys/create", { name: "One more" })).status).toBe(409);
  });

  it("keeps keys when every device is signed out", async () => {
    const { secret } = await create();
    expect((await portal("revoke-all", {})).status).toBe(200);
    expect(await (await epoch(secret)).json()).toEqual({ epoch: 2 });
  });
});
