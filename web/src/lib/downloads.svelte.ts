import { SvelteSet } from "svelte/reactivity";
import { api, ApiError, streamDownloads } from "./api";
import { content } from "./nsfw.svelte";
import { toasts, type ToastAction } from "./toast.svelte";
import type {
  Download,
  DownloadBulkAction,
  DownloadRequest,
  DownloadStatus,
  DownloadTools,
} from "./types";

/** The key a download is found by: one per provider and item. */
const keyOf = (provider: string, data: string) => `${provider}\n${data}`;

/** Whether two snapshots of a row say the same thing, so the earlier object can stay. */
function sameRow(a: Download, b: Download): boolean {
  const keys = Object.keys(b) as (keyof Download)[];
  return keys.length === Object.keys(a).length && keys.every((k) => a[k] === b[k]);
}

/** Statuses where the download is still going (or waiting its turn). */
export const ACTIVE: ReadonlySet<DownloadStatus> = new Set(["pending", "resolving", "downloading"]);

/** The statuses each "all" control acts on; the server skips the rest the same way. */
const BULK_STATUSES: Record<DownloadBulkAction, ReadonlySet<DownloadStatus>> = {
  pause: ACTIVE,
  resume: new Set(["paused"]),
  retry: new Set(["failed", "stopped"]),
  cancel: new Set([...ACTIVE, "paused"]),
  clear: new Set(["failed", "stopped"]),
};

/** The downloads an "all" control would change. */
export function bulkTargets(list: readonly Download[], action: DownloadBulkAction): Download[] {
  return list.filter((d) => BULK_STATUSES[action].has(d.status));
}

/** The "all" controls that would do something, in the order they're offered; stopping everything comes last. */
export function bulkActions(list: readonly Download[]) {
  return (["pause", "resume", "retry", "clear", "cancel"] as const)
    .map((action) => ({ action, targets: bulkTargets(list, action) }))
    .filter((a) => a.targets.length);
}

/** The heading over the unfinished downloads, which doesn't call failed ones "in progress". */
export function queueTitle(list: readonly Download[]): string {
  const all = (test: (s: DownloadStatus) => boolean) => list.every((d) => test(d.status));
  if (all((s) => s === "failed")) return "Failed";
  if (all((s) => s === "stopped")) return "Stopped";
  if (all((s) => s === "failed" || s === "stopped")) return "Failed or stopped";
  if (all((s) => ACTIVE.has(s) || s === "paused")) return "In progress";
  return "Not finished";
}

const BULK_DONE: Record<DownloadBulkAction, string> = {
  pause: "Paused",
  resume: "Resumed",
  retry: "Retrying",
  cancel: "Stopped",
  clear: "Removed",
};

/** A "View" link to the Downloads page for a toast, or none when that page is already open. */
function viewAction(): ToastAction | undefined {
  const here = typeof location !== "undefined" && location.pathname.startsWith("/downloads");
  return here ? undefined : { label: "View", href: "/downloads" };
}

/** Bytes as KB/MB/GB. */
export function formatBytes(n: number): string {
  if (n < 1024) return `${n} B`;
  const units = ["KB", "MB", "GB", "TB"];
  const text = (v: number) => {
    const one = v.toFixed(1);
    return Number(one) >= 100 ? v.toFixed(0) : one;
  };
  let v = n / 1024;
  let i = 0;
  // Carry on when the rounded text would read 1024, so 1048575 is "1.0 MB" and not "1024 KB".
  while (i < units.length - 1 && Number(text(v)) >= 1024) {
    v /= 1024;
    i++;
  }
  return `${text(v)} ${units[i]}`;
}

/** 0–1 when the size is known, else null. */
export function downloadFraction(d: Download): number | null {
  if (d.status === "done") return 1;
  return d.bytesTotal > 0 ? Math.min(1, d.bytesDone / d.bytesTotal) : null;
}

/** "Season 1 · Episode 2: Name", or the title for a movie. */
export function downloadLabel(d: Download): string {
  if (d.episode == null) return d.episodeName || d.title;
  const where = [d.season != null ? `S${d.season}` : null, `E${d.episode}`]
    .filter(Boolean)
    .join(" ");
  return d.episodeName ? `${where} · ${d.episodeName}` : where;
}

/** {@link downloadLabel} for a row that already shows the title: a movie is just "Movie". */
export function rowLabel(d: Download): string {
  const movie = d.episode == null && (!d.episodeName || d.episodeName === d.title);
  return movie ? "Movie" : downloadLabel(d);
}

export function downloadStatusText(d: Download): string {
  switch (d.status) {
    case "pending":
      return "Queued";
    case "resolving":
      return "Loading links…";
    case "downloading": {
      const parts = [formatBytes(d.bytesDone)];
      if (d.bytesTotal > 0) parts[0] += ` of ${formatBytes(d.bytesTotal)}`;
      if (d.speed > 0) parts.push(`${formatBytes(d.speed)}/s`);
      if (d.eta != null && d.eta > 0) parts.push(`${formatEta(d.eta)} left`);
      return parts.join(" · ");
    }
    case "paused":
      return d.bytesDone > 0 ? `Paused · ${formatBytes(d.bytesDone)}` : "Paused";
    case "done":
      return d.bytesDone > 0 ? `Downloaded · ${formatBytes(d.bytesDone)}` : "Downloaded";
    case "failed":
      return d.error ? `Failed: ${d.error}` : "Failed";
    case "stopped":
      return "Stopped";
  }
}

/** Seconds as "45s", "12 min" or "2 h 5 min", rounded once so the parts never carry over (7199 s is "2 h"). */
export function formatEta(seconds: number): string {
  const s = Math.round(seconds);
  if (s < 60) return `${s}s`;
  const m = Math.round(s / 60);
  if (m < 60) return `${m} min`;
  const rest = m % 60;
  return rest ? `${Math.floor(m / 60)} h ${rest} min` : `${m / 60} h`;
}

/**
 * The server's downloads, kept current over server-sent events while any screen that shows them is open. Downloads run
 * on the server, so closing the page doesn't stop them.
 */
class Downloads {
  /** Replaced, never changed in place: a row whose content is unchanged keeps its object (see {@link commit}). */
  list = $state.raw<Download[]>([]);
  /** Set by the first snapshot (or fetch) from the server, so a screen can tell "still loading" from "nothing yet". */
  loaded = $state(false);
  /** Whether the live stream is up; false while it is reconnecting. */
  connected = $state(true);
  tools = $state<DownloadTools | null>(null);
  /** Provider and item of the starts in flight, so a double click doesn't start the same download twice. */
  private starting = new SvelteSet<string>();
  /** How far {@link startMany} is, and for which title, while it runs. */
  progress = $state<{ provider: string; url: string; done: number; total: number } | null>(null);
  /** Bumped to reopen the stream (and its reconnect delay) after a failed first connection. */
  private epoch = $state(0);
  /** Counts every change to the list, so a fetch that started before a newer one can tell it is out of date. */
  private version = 0;
  private index = $derived.by(() => {
    const m = new Map<string, Download>();
    for (const d of this.list) {
      const k = keyOf(d.provider, d.data);
      if (!m.has(k)) m.set(k, d);
    }
    return m;
  });
  private stop: (() => void) | null = null;
  private users = 0;
  private fetchingTools = false;

  /** Whether the server can download (yt-dlp and aria2c found). */
  get available(): boolean {
    const t = this.tools;
    return !!t && t.enabled && !!t.ytDlp && !!t.aria2c;
  }

  /** Why downloading isn't possible, for a disabled button's tooltip. */
  get unavailableReason(): string {
    const t = this.tools;
    if (!t) return "Checking the server…";
    if (!t.enabled) return "Downloads are turned off in the server's config.toml";
    const missing = [!t.ytDlp && "yt-dlp", !t.aria2c && "aria2c"].filter(Boolean).join(" and ");
    return missing ? `Install ${missing} on the server to download` : "";
  }

  /** Asks the server which tools it has. A failure leaves `tools` as it was, so the next call tries again. */
  async refreshTools(): Promise<void> {
    if (this.fetchingTools) return;
    this.fetchingTools = true;
    try {
      const s = await api.status();
      this.tools = s.downloads ?? { enabled: false };
    } catch {
      // Offline or signed out: keep what we knew; the next use() retries.
    } finally {
      this.fetchingTools = false;
    }
  }

  /** Makes `next` the list, keeping the earlier object of every row that hasn't changed. */
  private commit(next: Download[]) {
    this.version++;
    const prev = new Map(this.list.map((d) => [d.id, d]));
    let changed = next.length !== this.list.length;
    const merged = next.map((d, i) => {
      const p = prev.get(d.id);
      const row = p && sameRow(p, d) ? p : d;
      if (row !== this.list[i]) changed = true;
      return row;
    });
    if (changed) this.list = merged;
  }

  /**
   * Fetches the list and replaces it: the stream only pushes changes, so this catches up after an action or a dropped
   * connection. Ignored when a newer change arrived while the request was out. A failure is left to the stream.
   */
  async refresh(): Promise<void> {
    const version = this.version;
    try {
      const list = await api.downloads();
      if (version !== this.version) return;
      this.commit(list);
      this.loaded = true;
    } catch {
      // Offline or signed out: the stream reports it.
    }
  }

  /** After a change on the server: a connected stream pushes it, so this fetches only without one. */
  private catchUp() {
    if (!this.stop || !this.connected) void this.refresh();
  }

  /** Reopens the stream and refetches, for when the first connection never came up. */
  reconnect() {
    this.connected = true;
    this.epoch++;
    void this.refresh();
  }

  /**
   * Starts following the list; call the returned function when the screen goes away. Also re-checks the server's
   * tools whenever downloading isn't available yet, so installing one doesn't need a reload.
   */
  use(): () => void {
    this.users++;
    if (!this.available) void this.refreshTools();
    if (!this.stop) {
      // A drop noticed during an earlier visit says nothing about this one.
      this.connected = true;
      // The effect reopens the stream when this device's NSFW choice changes, since the list is filtered by it.
      this.stop = $effect.root(() => {
        $effect(() => {
          void content.flag;
          void this.epoch;
          return streamDownloads(
            (list) => {
              this.commit(list);
              this.loaded = true;
            },
            (up) => {
              const was = this.connected;
              this.connected = up;
              if (up && !was) void this.refresh();
            },
          );
        });
      });
    }
    let released = false;
    return () => {
      if (released) return;
      released = true;
      this.users--;
      if (this.users === 0) {
        this.stop?.();
        this.stop = null;
      }
    };
  }

  /**
   * Like {@link use}, but only while the page is visible: the stream is released when the tab goes to the background
   * (a browser allows few connections per host) and reopened when it returns. Call the returned function to stop.
   */
  useWhileVisible(): () => void {
    let release: (() => void) | null = null;
    const sync = () => {
      if (document.visibilityState === "visible") release ??= this.use();
      else {
        release?.();
        release = null;
      }
    };
    sync();
    document.addEventListener("visibilitychange", sync);
    return () => {
      document.removeEventListener("visibilitychange", sync);
      release?.();
      release = null;
    };
  }

  /** How many downloads are running or waiting. */
  get activeCount(): number {
    let n = 0;
    for (const d of this.list) if (ACTIVE.has(d.status)) n++;
    return n;
  }

  find(provider: string, data: string): Download | undefined {
    return this.index.get(keyOf(provider, data));
  }

  /** Whether a start for this item is in flight. */
  isStarting(provider: string, data: string): boolean {
    return this.starting.has(keyOf(provider, data));
  }

  /**
   * Starts downloading; only the identifying fields are sent, not the episode list a target may carry along. A second
   * call for the same item while one is in flight is ignored, and an item the server already has is reported as such,
   * unless `replace` asks to download a finished one again.
   */
  async start(
    t: { provider: string; url: string; data: string },
    linkId?: string,
    replace = false,
  ) {
    const k = keyOf(t.provider, t.data);
    if (this.starting.has(k)) return;
    this.starting.add(k);
    const before = this.find(t.provider, t.data);
    // Enqueueing a paused or failed row restarts it, so only a running or waiting one was "already queued".
    const existed = !!before && ACTIVE.has(before.status);
    try {
      const request: DownloadRequest = {
        provider: t.provider,
        url: t.url,
        data: t.data,
        ...(linkId ? { linkId } : {}),
        ...(replace ? { replace } : {}),
      };
      const d = await api.download(request);
      this.upsert(d);
      const started = d.status !== "done" && !existed;
      toasts.show(
        d.status === "done"
          ? "Already downloaded"
          : existed
            ? "Already queued"
            : "Downloading on the server",
        false,
        viewAction(),
        {
          detail:
            [d.title, d.episode != null ? downloadLabel(d) : ""].filter(Boolean).join(" · ") ||
            undefined,
          icon: started ? "download" : "success",
        },
      );
      this.catchUp();
    } catch (e) {
      toasts.error(e);
    } finally {
      this.starting.delete(k);
    }
  }

  /** True while {@link startMany} is running, so a second click doesn't queue the same episodes twice. */
  bulkBusy = $state(false);

  /** Whether an episode still needs queuing: it has no download, or its download was stopped. */
  needsDownload(provider: string, data: string): boolean {
    const d = this.find(provider, data);
    return !d || d.status === "stopped";
  }

  /** "2 failed and 1 paused" for the episodes among `data` that are stuck and need a decision, or "". */
  heldText(provider: string, data: readonly string[]): string {
    let failed = 0;
    let paused = 0;
    for (const x of data) {
      const s = this.find(provider, x)?.status;
      if (s === "failed") failed++;
      else if (s === "paused") paused++;
    }
    return [failed && `${failed} failed`, paused && `${paused} paused`]
      .filter(Boolean)
      .join(" and ");
  }

  /**
   * Queues several episodes of one title, in order, with a single summary toast. Episodes that are already queued,
   * running, paused, failed or done are left alone (retrying those is a choice for the Downloads page). Stops at the
   * first error, since one failure (the title gone, the server's tools missing) would repeat for the rest.
   */
  async startMany(title: { provider: string; url: string }, data: string[]): Promise<void> {
    if (this.bulkBusy) return;
    const todo = data.filter((x) => this.needsDownload(title.provider, x));
    if (!todo.length) {
      const held = this.heldText(title.provider, data);
      toasts.show(
        held
          ? `Nothing new to queue: ${held}. Retry or resume them in Downloads`
          : "Everything here is already downloaded or queued",
      );
      return;
    }
    this.bulkBusy = true;
    const { provider, url } = title;
    this.progress = { provider, url, done: 0, total: todo.length };
    const keys = todo.map((x) => keyOf(title.provider, x));
    for (const k of keys) this.starting.add(k);
    let queued = 0;
    try {
      for (const [i, x] of todo.entries()) {
        this.upsert(await api.download({ provider: title.provider, url: title.url, data: x }));
        this.starting.delete(keys[i]);
        queued++;
        this.progress = { provider, url, done: queued, total: todo.length };
      }
      toasts.show(
        `Queued ${queued} episode${queued === 1 ? "" : "s"} to download on the server`,
        false,
        viewAction(),
      );
    } catch (e) {
      if (queued) toasts.show(`Queued ${queued} of ${todo.length} before it failed`);
      toasts.error(e);
    } finally {
      for (const k of keys) this.starting.delete(k);
      this.progress = null;
      this.bulkBusy = false;
      this.catchUp();
    }
  }

  /** Resolves to whether the server accepted it (a failure is shown as a toast). */
  async action(d: Download, action: "pause" | "resume" | "retry" | "cancel"): Promise<boolean> {
    try {
      await api.downloadAction(d.id, action);
      this.catchUp();
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    }
  }

  /**
   * Applies [action] to [targets] on the server in one step (so a slot freed by pausing can't start one about to be
   * paused). Resolves to whether the server accepted it; a failure is shown as a toast, a success as a summary.
   */
  async bulk(action: DownloadBulkAction, targets: readonly Download[]): Promise<boolean> {
    if (!targets.length) return true;
    try {
      const { changed } = await api.bulkDownloads(
        action,
        targets.map((d) => d.id),
      );
      if (action === "clear") {
        const gone = new Set(targets.map((d) => d.id));
        this.commit(this.list.filter((d) => !gone.has(d.id)));
      }
      toasts.show(`${BULK_DONE[action]} ${changed} download${changed === 1 ? "" : "s"}`);
      // Rows were dropped above on a guess; the server may have skipped some.
      if (action === "clear") void this.refresh();
      else this.catchUp();
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    }
  }

  /** Deletes on the server and drops the row. One the server no longer has (a retry, another device) counts too. */
  private async discard(id: number, files: boolean) {
    try {
      await api.deleteDownload(id, files);
    } catch (e) {
      if (!(e instanceof ApiError && e.status === 404)) throw e;
    }
    this.commit(this.list.filter((x) => x.id !== id));
  }

  /** Resolves to whether the server removed it (a failure is shown as a toast). */
  async remove(d: Download, files: boolean): Promise<boolean> {
    try {
      await this.discard(d.id, files);
      this.catchUp();
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    }
  }

  /**
   * Removes several downloads one after another, with a single summary toast. Resolves to whether all of them went;
   * it stops at the first failure (shown as a toast), leaving the rest in the list so the action can be retried.
   */
  async removeMany(targets: readonly Download[], files: boolean): Promise<boolean> {
    let removed = 0;
    try {
      for (const d of targets) {
        await this.discard(d.id, files);
        removed++;
      }
      toasts.show(`Deleted ${removed} download${removed === 1 ? "" : "s"}`);
      return true;
    } catch (e) {
      if (removed) toasts.show(`Deleted ${removed} of ${targets.length} before it failed`);
      toasts.error(e);
      return false;
    } finally {
      if (removed) this.catchUp();
    }
  }

  async reorder(ids: number[]) {
    try {
      await api.reorderDownloads(ids);
      this.catchUp();
    } catch (e) {
      toasts.error(e);
    }
  }

  private upsert(d: Download) {
    const i = this.list.findIndex((x) => x.id === d.id);
    // The stream can deliver a newer state before the request's own response arrives.
    if (i !== -1 && this.list[i].updated > d.updated) return;
    this.commit(i === -1 ? [...this.list, d] : this.list.with(i, d));
  }
}

export const downloads = new Downloads();
