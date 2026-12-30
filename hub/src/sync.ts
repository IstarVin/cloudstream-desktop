import { failed, field, Failure, json, random } from "./http";

/**
 * One thing the servers share, such as a title in the library. What the kinds, keys and values mean is the servers' business
 * (docs/SYNC.md); here an item is only newer or older than another with the same kind and key.
 */
export interface Change {
  kind: string;
  key: string;
  /** Null for a deleted item. */
  value: string | null;
  /** When it was changed, in milliseconds, by the clock of the server that did. */
  changed: number;
}

/** The largest request. Servers send their changes in batches that stay below it. */
export const MAX_REQUEST = 1_000_000;
/** How much one answer holds: whichever comes first. A single larger item still goes out, alone. */
const PAGE_ITEMS = 500;
const PAGE_CHARS = 500_000;
/** An item with its key. The storage takes 2 MB a row. */
const MAX_ITEM = 256_000;
/** How far ahead of the hub's clock a time can be; anything beyond is a wrong clock. */
const CLOCK_LEEWAY = 5_000;

function readChanges(data: Record<string, unknown>, now: number): Change[] {
  const list = data.changes ?? [];
  if (!Array.isArray(list)) throw new Failure(400, "Invalid changes");
  return list.map((item: unknown) => {
    if (!item || typeof item !== "object") throw new Failure(400, "Invalid change");
    const { value, changed, ...rest } = item as Record<string, unknown>;
    const kind = field(rest, "kind", 32);
    const key = field(rest, "key", MAX_ITEM);
    if (value !== null && typeof value !== "string") throw new Failure(400, "Invalid value");
    if (key.length + (value?.length ?? 0) > MAX_ITEM) throw new Failure(400, "Item too large");
    if (typeof changed !== "number" || !Number.isSafeInteger(changed) || changed < 0)
      throw new Failure(400, "Invalid changed");
    // Or a clock that runs ahead would win every conflict until that time has come. Never set back further than what may be
    // stored already: a server that builds on such a time gives its change a later one, which has to count as later.
    return { kind, key, value, changed: Math.min(changed, now + CLOCK_LEEWAY) };
  });
}

/** What the servers of one owner share. Only the Worker reaches it, and only for a server with a valid API key. */
export class SyncStore {
  private readonly sql: SqlStorage;

  constructor(private readonly ctx: DurableObjectState) {
    this.sql = ctx.storage.sql;
    // `staged` holds the data that is to replace everything, until all of it is there.
    for (const table of ["items", "staged"])
      this.sql.exec(`CREATE TABLE IF NOT EXISTS ${table}(
        kind TEXT NOT NULL, key TEXT NOT NULL, value TEXT, changed INTEGER NOT NULL, seq INTEGER NOT NULL,
        PRIMARY KEY(kind, key)) WITHOUT ROWID`);
    this.sql.exec("CREATE UNIQUE INDEX IF NOT EXISTS items_by_seq ON items(seq)");
    this.sql.exec("CREATE TABLE IF NOT EXISTS meta(name TEXT PRIMARY KEY, value TEXT NOT NULL)");
  }

  private meta(name: string): string | undefined {
    const [row] = this.sql
      .exec<{ value: string }>("SELECT value FROM meta WHERE name = ?", name)
      .toArray();
    return row?.value;
  }
  private setMeta(name: string, value: string) {
    this.sql.exec("INSERT OR REPLACE INTO meta(name, value) VALUES(?, ?)", name, value);
  }

  /** Names the data as a whole. Another one means that it was replaced, so what a server knows of it is void. */
  private generation(): string {
    const known = this.meta("generation");
    if (known) return known;
    const fresh = random();
    this.setMeta("generation", fresh);
    return fresh;
  }
  /** Of the last change taken. It is kept apart from the items, as the newest of those can be overwritten. */
  private seq = () => Number(this.meta("seq") ?? 0);

  async fetch(request: Request): Promise<Response> {
    try {
      const { action, data } = (await request.json()) as {
        action: string;
        data: Record<string, unknown>;
      };
      return json(
        this.ctx.storage.transactionSync(() => {
          if (action === "status") return this.status();
          if (action === "sync") return this.sync(data);
          if (action === "replace") return this.replace(data);
          throw new Failure(404, "Not found");
        }),
      );
    } catch (e) {
      return failed(e);
    }
  }

  private status() {
    const counts: Record<string, number> = {};
    const rows = this.sql.exec<{ kind: string; n: number }>(
      "SELECT kind, count(*) AS n FROM items WHERE value IS NOT NULL GROUP BY kind",
    );
    for (const { kind, n } of rows) counts[kind] = n;
    return { generation: this.generation(), seq: this.seq(), now: Date.now(), counts };
  }

  private sync(data: Record<string, unknown>) {
    const now = Date.now();
    const generation = this.generation();
    if (field(data, "generation", 64) !== generation) return { generation, now, replaced: true };
    const since = data.since;
    if (typeof since !== "number" || !Number.isSafeInteger(since) || since < 0)
      throw new Failure(400, "Invalid since");

    const before = this.seq();
    let seq = before;
    for (const c of readChanges(data, now)) {
      // Of two changes at the same time the one that got here first stays; the other server takes it over.
      const taken = this.sql.exec(
        `INSERT INTO items(kind, key, value, changed, seq) VALUES(?, ?, ?, ?, ?)
         ON CONFLICT(kind, key) DO UPDATE SET value = excluded.value, changed = excluded.changed, seq = excluded.seq
         WHERE excluded.changed > items.changed RETURNING seq`,
        c.kind,
        c.key,
        c.value,
        c.changed,
        seq + 1,
      );
      if (taken.toArray().length) seq++;
    }
    if (seq !== before) this.setMeta("seq", String(seq));

    // Up to `before`: what was just taken came from the server that asks.
    const changes: Change[] = [];
    let last = since;
    let chars = 0;
    let more = false;
    const rows = this.sql.exec<{
      kind: string;
      key: string;
      value: string | null;
      changed: number;
      seq: number;
    }>(
      "SELECT kind, key, value, changed, seq FROM items WHERE seq > ? AND seq <= ? ORDER BY seq LIMIT ?",
      since,
      before,
      PAGE_ITEMS + 1,
    );
    for (const { seq: at, ...change } of rows) {
      chars += change.key.length + (change.value?.length ?? 0);
      if (changes.length === PAGE_ITEMS || (changes.length > 0 && chars > PAGE_CHARS)) {
        more = true;
        break;
      }
      changes.push(change);
      last = at;
    }
    return { generation, seq: more ? last : seq, now, changes, more };
  }

  /**
   * Puts one server's data in place of everything. It comes in batches under one `upload` name and takes effect with the
   * last, so a server that breaks off halfway has changed nothing.
   */
  private replace(data: Record<string, unknown>) {
    const now = Date.now();
    const generation = this.generation();
    // Somebody else replaced or filled it since the server looked.
    if (field(data, "generation", 64) !== generation)
      throw new Failure(409, "The hub's data changed meanwhile. Try again.");
    const upload = field(data, "upload", 64);
    if (this.meta("upload") !== upload) {
      this.sql.exec("DELETE FROM staged");
      this.setMeta("upload", upload);
      // A last batch of an upload that another one has pushed aside would put half of the data in place.
      if (data.first !== true) throw new Failure(409, "Another server is uploading. Try again.");
    } else if (data.first === true) this.sql.exec("DELETE FROM staged");
    for (const c of readChanges(data, now))
      this.sql.exec(
        "INSERT OR REPLACE INTO staged(kind, key, value, changed, seq) VALUES(?, ?, ?, ?, 0)",
        c.kind,
        c.key,
        c.value,
        c.changed,
      );
    if (data.last !== true) return { generation, seq: this.seq(), now };

    this.sql.exec("DELETE FROM items");
    this.sql.exec(
      `INSERT INTO items(kind, key, value, changed, seq)
       SELECT kind, key, value, changed, row_number() OVER (ORDER BY kind, key) FROM staged`,
    );
    this.sql.exec("DELETE FROM staged");
    this.sql.exec("DELETE FROM meta WHERE name = 'upload'");
    const { n } = this.sql.exec<{ n: number }>("SELECT count(*) AS n FROM items").one();
    this.setMeta("seq", String(n));
    const fresh = random();
    this.setMeta("generation", fresh);
    return { generation: fresh, seq: n, now };
  }
}
