import { runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { beforeEach, describe, expect, it } from "vitest";
import type { Change } from "../src/sync";

const SELF = exports.default;
const origin = "https://auth.example";
const secret = `csk_${"a".repeat(64)}`;

interface Answer {
  generation: string;
  seq: number;
  now: number;
  changes: Change[];
  more: boolean;
  replaced?: boolean;
  counts: Record<string, number>;
}

const call = (path: string, data: object, key = secret) =>
  SELF.fetch(`${origin}/api/server/${path}`, {
    method: "POST",
    headers: { "content-type": "application/json", authorization: `Bearer ${key}` },
    body: JSON.stringify({ serverId: "a", serverName: "A", ...data }),
  });
async function ok(path: string, data: object = {}): Promise<Answer> {
  const res = await call(path, data);
  expect(res.status, await res.clone().text()).toBe(200);
  return res.json();
}
const item = (key: string, value: string | null, changed: number, kind = "history"): Change => ({
  kind,
  key,
  value,
  changed,
});

/** A server as the hub sees one: it remembers the generation and how far it has read. */
class Client {
  generation = "";
  seq = 0;
  async join() {
    this.generation = (await ok("sync/status")).generation;
    return this;
  }
  async sync(...changes: Change[]): Promise<Answer> {
    const answer = await ok("sync", { generation: this.generation, since: this.seq, changes });
    if (!answer.replaced) this.seq = answer.seq;
    return answer;
  }
}

describe("sync", () => {
  let a: Client, b: Client;

  beforeEach(async () => {
    const { AUTH, SYNC } = env as any;
    const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(secret));
    const hash = Array.from(new Uint8Array(bytes), (x) => x.toString(16).padStart(2, "0")).join("");
    await runInDurableObject(AUTH.get(AUTH.idFromName("owner")), async (_o, state) => {
      await state.storage.deleteAll();
      await state.storage.put({
        account: { username: "owner", salt: "", hash: "", epoch: 1 },
        [`apikey:${hash}`]: { id: "1", name: "A", createdAt: 1, lastUsedAt: 0, serverName: "" },
      });
    });
    await runInDurableObject(SYNC.get(SYNC.idFromName("owner")), async (_o, state) => {
      for (const table of ["items", "staged", "meta"])
        state.storage.sql.exec(`DELETE FROM ${table}`);
    });
    a = await new Client().join();
    b = await new Client().join();
  });

  it("takes API keys only", async () => {
    expect((await call("sync/status", {}, `csk_${"b".repeat(64)}`)).status).toBe(401);
    const shared = "test-service-secret-at-least-32-characters";
    expect((await call("sync/status", {}, shared)).status).toBe(401);
    expect((await call("key", {}, shared)).status).toBe(401);
    expect((await call("epoch", {}, shared)).status).toBe(200);
    expect((await SELF.fetch(`${origin}/api/server/sync`)).status).toBe(405);
    expect((await call("sync/other", {})).status).toBe(404);
  });

  it("hands a change to the others and not back to who made it", async () => {
    expect((await a.sync(item("x", "1", 100))).changes).toEqual([]);
    expect((await b.sync()).changes).toEqual([item("x", "1", 100)]);
    expect((await b.sync()).changes).toEqual([]);
    expect((await a.sync()).changes).toEqual([]);
  });

  it("keeps the newest, whatever the order they arrive in", async () => {
    await a.sync(item("x", "new", 200));
    // b was offline: its older change is refused, and the newer one comes with the answer.
    expect((await b.sync(item("x", "old", 100))).changes).toEqual([item("x", "new", 200)]);
    expect((await a.sync()).changes).toEqual([]);
    await b.sync(item("x", "newest", 300));
    expect((await a.sync()).changes).toEqual([item("x", "newest", 300)]);
  });

  it("settles a tie for both by what came first", async () => {
    await a.sync(item("x", "a", 100));
    expect((await b.sync(item("x", "b", 100))).changes).toEqual([item("x", "a", 100)]);
    expect((await a.sync()).changes).toEqual([]);
  });

  it("takes the same change twice without a new number", async () => {
    // The answer to the first got lost.
    const first = await ok("sync", {
      generation: a.generation,
      since: 0,
      changes: [item("x", "1", 100)],
    });
    expect((await a.sync(item("x", "1", 100))).seq).toBe(first.seq);
  });

  it("keeps deletions, and an older change doesn't undo one", async () => {
    await a.sync(item("x", "1", 100));
    await a.sync(item("x", null, 200));
    expect((await b.sync(item("x", "late", 150))).changes).toEqual([item("x", null, 200)]);
    expect((await ok("sync/status")).counts).toEqual({});
    await b.sync(item("x", "again", 300));
    expect((await ok("sync/status")).counts).toEqual({ history: 1 });
  });

  it("keeps kinds apart", async () => {
    await a.sync(item("x", "1", 100, "position"), item("x", "2", 100, "watched"));
    expect((await ok("sync/status")).counts).toEqual({ position: 1, watched: 1 });
  });

  it("doesn't let a clock that runs ahead win from then on", async () => {
    const year = 365 * 86_400_000;
    await a.sync(item("x", "ahead", Date.now() + year));
    const [got] = (await b.sync()).changes;
    expect(got.changed).toBeLessThanOrEqual(Date.now() + 5000);
    // Servers date a change to what they know later than that, and it counts although it is ahead, too.
    await b.sync(item("x", "after", got.changed + 1));
    expect((await a.sync()).changes[0].value).toBe("after");
  });

  it("answers in pages", async () => {
    const many = Array.from({ length: 1200 }, (_, i) => item(`k${i}`, "v", 100));
    await a.sync(...many);
    const seen: string[] = [];
    let answer: Answer;
    do {
      answer = await b.sync();
      expect(answer.changes.length).toBeLessThanOrEqual(500);
      seen.push(...answer.changes.map((c) => c.key));
    } while (answer.more);
    expect(seen).toEqual(many.map((c) => c.key));
  });

  it("splits by size too, and lets a large item through alone", async () => {
    const big = "x".repeat(200_000);
    for (const key of ["1", "2", "3"]) await a.sync(item(key, big, 100));
    const first = await b.sync();
    expect(first.changes.map((c) => c.key)).toEqual(["1", "2"]);
    expect(first.more).toBe(true);
    expect((await b.sync()).changes.map((c) => c.key)).toEqual(["3"]);
  });

  it("loses nothing when a server sends while it still has pages to read", async () => {
    await a.sync(...Array.from({ length: 600 }, (_, i) => item(`k${i}`, "v", 100)));
    const first = await b.sync(item("mine", "1", 100));
    expect(first.more).toBe(true);
    const rest = await b.sync();
    expect(first.changes.length + rest.changes.length).toBeGreaterThanOrEqual(600);
    expect((await a.sync()).changes).toEqual([item("mine", "1", 100)]);
  });

  it("refuses what it can't store, and takes none of the batch", async () => {
    const good = item("good", "1", 100);
    const send = (changes: unknown) =>
      call("sync", { generation: a.generation, since: 0, changes });
    expect((await send([good, { ...good, changed: "1" }])).status).toBe(400);
    expect((await send([good, item("big", "x".repeat(260_000), 1)])).status).toBe(400);
    expect((await send([good, { ...good, value: 5 }])).status).toBe(400);
    expect((await send("x")).status).toBe(400);
    expect((await call("sync", { generation: a.generation, since: -1 })).status).toBe(400);
    expect((await ok("sync/status")).counts).toEqual({});
  });

  describe("replacing everything", () => {
    const replace = (c: Client, upload: string, data: object) =>
      call("sync/replace", { generation: c.generation, upload, ...data });

    it("takes effect with the last batch, and tells the others", async () => {
      await b.sync(item("old", "1", 900));
      await replace(a, "u1", { first: true, changes: [item("x", "1", 100)] });
      expect((await b.sync()).replaced).toBeUndefined();
      const res = await replace(a, "u1", { last: true, changes: [item("y", "2", 100)] });
      const done = (await res.json()) as Answer;
      expect(done.generation).not.toBe(a.generation);

      const told = await b.sync(item("unsent", "1", 950));
      expect(told).toMatchObject({ replaced: true, generation: done.generation });
      b = await new Client().join();
      expect((await b.sync()).changes.map((c) => c.key)).toEqual(["x", "y"]);

      a.generation = done.generation;
      a.seq = done.seq;
      expect((await a.sync(item("z", "3", 100))).changes).toEqual([]);
      expect((await b.sync()).changes.map((c) => c.key)).toEqual(["z"]);
    });

    it("lets one of two servers fill an empty hub", async () => {
      expect((await replace(a, "u1", { first: true, last: true, changes: [] })).status).toBe(200);
      expect((await replace(b, "u2", { first: true, last: true, changes: [] })).status).toBe(409);
    });

    it("never puts half of an upload in place", async () => {
      await b.sync(item("kept", "1", 100));
      await replace(a, "u1", { first: true, changes: [item("x", "1", 100)] });
      await replace(b, "u2", { first: true, changes: [item("y", "1", 100)] });
      expect((await replace(a, "u1", { last: true, changes: [] })).status).toBe(409);
      expect((await ok("sync/status")).counts).toEqual({ history: 1 });
      expect((await a.sync()).changes).toEqual([item("kept", "1", 100)]);
    });
  });
});
