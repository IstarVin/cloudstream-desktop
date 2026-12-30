import { runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";

const SELF = exports.default;
const origin = "https://hub.example";
const password = "test-owner-password-123";

function owner<T>(work: (state: DurableObjectState) => Promise<T>): Promise<T> {
  const namespace = (env as any).OWNER;
  return runInDurableObject(namespace.get(namespace.idFromName("owner")), (_instance, state) =>
    work(state),
  );
}
const portal = (path: string, data?: object, cookie = "", source = origin) =>
  SELF.fetch(`${origin}/api/${path}`, {
    method: data ? "POST" : "GET",
    headers: {
      "content-type": "application/json",
      origin: source,
      cookie,
      "CF-Connecting-IP": "192.0.2.1",
    },
    body: data ? JSON.stringify(data) : undefined,
  });
const session = (res: Response) => res.headers.get("set-cookie")!.split(";")[0];
async function login(username = "owner", secret = password) {
  const res = await portal("login", { username, password: secret });
  expect(res.status).toBe(200);
  return session(res);
}

describe("the owner's account", () => {
  beforeEach(() =>
    owner(async (state) => {
      await state.storage.deleteAll();
      await state.storage.deleteAlarm();
    }),
  );

  it("signs in and out of the portal", async () => {
    const cookie = await login();
    expect(await (await portal("account", undefined, cookie)).json()).toEqual({
      username: "owner",
    });
    expect((await portal("logout", {}, cookie)).status).toBe(200);
    expect((await portal("account", undefined, cookie)).status).toBe(401);
  });

  it("takes changes only from the portal's own pages", async () => {
    const credentials = { username: "owner", password };
    expect((await portal("login", credentials, "", "https://evil.example")).status).toBe(403);
    expect((await portal("account", { ...credentials, currentPassword: password })).status).toBe(
      401,
    );
  });

  it("changes the credentials and ends the other sessions", async () => {
    const cookie = await login(),
      other = await login();
    const next = { username: "new-owner", password: "new-owner-password-123" };
    expect((await portal("account", { ...next, currentPassword: "wrong" }, cookie)).status).toBe(
      401,
    );
    const changed = await portal("account", { ...next, currentPassword: password }, cookie);
    expect(changed.status).toBe(200);
    for (const old of [cookie, other])
      expect((await portal("account", undefined, old)).status).toBe(401);
    expect((await portal("account", undefined, session(changed))).status).toBe(200);
    expect((await portal("login", { username: "owner", password })).status).toBe(401);
    await login(next.username, next.password);
  });

  it("rate limits incorrect passwords", async () => {
    for (let i = 0; i < 5; i++)
      expect((await portal("login", { username: "owner", password: "wrong" })).status).toBe(401);
    expect((await portal("login", { username: "owner", password: "wrong" })).status).toBe(429);
  });

  it("does not keep waking an idle owner object without expiring records", async () => {
    expect((await portal("account")).status).toBe(401);
    expect(await owner((state) => state.storage.getAlarm())).toBeNull();
  });

  it("doesn't sign devices in", async () => {
    for (const path of ["server/device", "server/login", "server/epoch"])
      expect((await portal(path, { serverId: "a" })).status, path).toBe(401);
    const cookie = await login();
    expect((await portal("device/approve", { userCode: "ABC234" }, cookie)).status).toBe(404);
  });

  it("keeps its own key check out of reach", async () => {
    const res = await SELF.fetch(`${origin}/key`, { method: "POST", body: "{}" });
    expect(res.status).toBe(405);
  });

  it("serves the portal with restrictive browser headers", async () => {
    const res = await SELF.fetch(`${origin}/`);
    expect(res.status).toBe(200);
    expect(await res.text()).toContain("Cloudstream Hub");
    expect(res.headers.get("content-security-policy")).toContain("frame-ancestors 'none'");
    // The portal's own font and logo.
    expect(res.headers.get("content-security-policy")).toContain("font-src 'self'; img-src 'self'");
    expect(res.headers.get("cache-control")).toBe("no-store");
  });
});
