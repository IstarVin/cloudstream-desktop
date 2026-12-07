import { api, streamDownloads } from "./api";
import { content } from "./nsfw.svelte";
import { toasts } from "./toast.svelte";
import type { Download, DownloadBulkAction, DownloadStatus, DownloadTools } from "./types";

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

const BULK_DONE: Record<DownloadBulkAction, string> = {
  pause: "Paused",
  resume: "Resumed",
  retry: "Retrying",
  cancel: "Stopped",
  clear: "Removed",
};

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
  list = $state<Download[]>([]);
  /** Set by the first snapshot from the server, so a screen can tell "still loading" from "nothing yet". */
  loaded = $state(false);
  /** Whether the live stream is up; false while it is reconnecting. */
  connected = $state(true);
  tools = $state<DownloadTools | null>(null);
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

  /**
   * Starts following the list; call the returned function when the screen goes away. Also re-checks the server's
   * tools whenever downloading isn't available yet, so installing one doesn't need a reload.
   */
  use(): () => void {
    this.users++;
    if (!this.available) void this.refreshTools();
    if (!this.stop) {
      // The effect reopens the stream when this device's NSFW choice changes, since the list is filtered by it.
      this.stop = $effect.root(() => {
        $effect(() => {
          void content.flag;
          return streamDownloads(
            (list) => {
              this.list = list;
              this.loaded = true;
            },
            (up) => (this.connected = up),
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

  find(provider: string, data: string): Download | undefined {
    return this.list.find((d) => d.provider === provider && d.data === data);
  }

  /** Starts downloading; only the identifying fields are sent, not the episode list a target may carry along. */
  async start(t: { provider: string; url: string; data: string }, linkId?: string) {
    try {
      const d = await api.download({
        provider: t.provider,
        url: t.url,
        data: t.data,
        ...(linkId ? { linkId } : {}),
      });
      this.upsert(d);
      toasts.show(
        d.status === "done"
          ? "Already downloaded"
          : `Downloading ${downloadLabel(d)} on the server`,
      );
    } catch (e) {
      toasts.error(e);
    }
  }

  /** True while {@link startMany} is running, so a second click doesn't queue the same episodes twice. */
  bulkBusy = $state(false);

  /** Whether an episode still needs queuing: it has no download, or its download was stopped. */
  needsDownload(provider: string, data: string): boolean {
    const d = this.find(provider, data);
    return !d || d.status === "stopped";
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
      toasts.show("Everything here is already downloaded or queued");
      return;
    }
    this.bulkBusy = true;
    let queued = 0;
    try {
      for (const x of todo) {
        this.upsert(await api.download({ provider: title.provider, url: title.url, data: x }));
        queued++;
      }
      toasts.show(`Queued ${queued} episode${queued === 1 ? "" : "s"} to download on the server`);
    } catch (e) {
      if (queued) toasts.show(`Queued ${queued} of ${todo.length} before it failed`);
      toasts.error(e);
    } finally {
      this.bulkBusy = false;
    }
  }

  /** Resolves to whether the server accepted it (a failure is shown as a toast). */
  async action(d: Download, action: "pause" | "resume" | "retry" | "cancel"): Promise<boolean> {
    try {
      await api.downloadAction(d.id, action);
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
        this.list = this.list.filter((d) => !gone.has(d.id));
      }
      toasts.show(`${BULK_DONE[action]} ${changed} download${changed === 1 ? "" : "s"}`);
      return true;
    } catch (e) {
      toasts.error(e);
      return false;
    }
  }

  /** Resolves to whether the server removed it (a failure is shown as a toast). */
  async remove(d: Download, files: boolean): Promise<boolean> {
    try {
      await api.deleteDownload(d.id, files);
      this.list = this.list.filter((x) => x.id !== d.id);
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
        await api.deleteDownload(d.id, files);
        this.list = this.list.filter((x) => x.id !== d.id);
        removed++;
      }
      toasts.show(`Deleted ${removed} download${removed === 1 ? "" : "s"}`);
      return true;
    } catch (e) {
      if (removed) toasts.show(`Deleted ${removed} of ${targets.length} before it failed`);
      toasts.error(e);
      return false;
    }
  }

  async reorder(ids: number[]) {
    try {
      await api.reorderDownloads(ids);
    } catch (e) {
      toasts.error(e);
    }
  }

  private upsert(d: Download) {
    const i = this.list.findIndex((x) => x.id === d.id);
    if (i === -1) this.list = [...this.list, d];
    else this.list[i] = d;
  }
}

export const downloads = new Downloads();
