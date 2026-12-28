import { beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { api, ApiError } from "./api";
import {
  bulkActions,
  bulkTargets,
  canChooseSource,
  downloadFraction,
  downloadLabel,
  downloads,
  downloadStatusText,
  formatBytes,
  formatEta,
  linkName,
  questionFits,
  queueTitle,
  rowLabel,
  stillAsked,
} from "./downloads.svelte";
import type { Download } from "./types";

vi.mock("./api", async (importOriginal) => ({
  ApiError: (await importOriginal<typeof import("./api")>()).ApiError,
  api: {
    download: vi.fn(),
    downloadAction: vi.fn(),
    deleteDownload: vi.fn(),
    bulkDownloads: vi.fn(),
    status: vi.fn(),
    downloadTools: vi.fn(),
    downloads: vi.fn(() => Promise.reject(new Error("offline"))),
  },
  streamDownloads: vi.fn(() => () => {}),
}));
const toast = vi.hoisted(() => ({ show: vi.fn(), error: vi.fn() }));
vi.mock("./toast.svelte", () => ({ toasts: toast }));

const base: Download = {
  id: 1,
  provider: "P",
  url: "u",
  data: "d",
  title: "Show",
  mode: "auto",
  status: "downloading",
  bytesDone: 512 * 1024 * 1024,
  bytesTotal: 2 * 1024 * 1024 * 1024,
  speed: 5 * 1024 * 1024,
  eta: 300,
  season: 1,
  episode: 2,
  episodeName: "Pilot",
  position: 0,
  created: 0,
  updated: 0,
};

describe("downloads", () => {
  it("formats sizes", () => {
    expect(formatBytes(900)).toBe("900 B");
    expect(formatBytes(1536)).toBe("1.5 KB");
    expect(formatBytes(300 * 1024 * 1024)).toBe("300 MB");
  });

  it("labels episodes and movies", () => {
    expect(downloadLabel(base)).toBe("S1 E2 · Pilot");
    expect(downloadLabel({ ...base, season: null, episodeName: null })).toBe("E2");
    expect(downloadLabel({ ...base, episode: null, episodeName: null })).toBe("Show");
  });

  it("names the link without what the page already says", () => {
    expect(linkName({ ...base, source: "Pickle", quality: "1080p" })).toBe("Pickle 1080p");
    expect(linkName({ ...base, source: "P", quality: "1080p" })).toBe("1080p");
    expect(linkName({ ...base, source: "Pickle", quality: "Auto" })).toBe("Pickle");
    expect(linkName({ ...base, source: "P", quality: "Auto" })).toBe("");
    expect(linkName({ ...base, source: null, quality: null })).toBe("");
  });

  it("describes progress", () => {
    expect(downloadStatusText(base)).toBe("512 MB of 2.0 GB · 5.0 MB/s · 5 min left");
    expect(downloadFraction(base)).toBe(0.25);
    expect(downloadFraction({ ...base, bytesTotal: 0 })).toBeNull();
    expect(downloadFraction({ ...base, status: "done" })).toBe(1);
    expect(downloadStatusText({ ...base, status: "failed", error: "No links" })).toBe(
      "Failed: No links",
    );
  });

  it("tells the two versions of an episode apart", () => {
    const dubbed: Download = { ...base, dub: "Dubbed" };
    expect(downloadLabel(dubbed)).toBe("S1 E2 · Pilot · Dubbed");
    expect(downloadLabel({ ...base, dub: "Subbed", episodeName: null })).toBe("S1 E2 · Subbed");
    expect(rowLabel(dubbed)).toBe("S1 E2 · Pilot · Dubbed");
    expect(downloadLabel({ ...dubbed, episodeName: "Pilot (Dub)" })).toBe("S1 E2 · Pilot (Dub)");
    expect(downloadLabel({ ...base, dub: "Subbed", episodeName: "Subway" })).toBe(
      "S1 E2 · Subway · Subbed",
    );
    const movie = { ...dubbed, season: null, episode: null, episodeName: null };
    expect(rowLabel(movie)).toBe("Movie · Dubbed");
    expect(downloadLabel(movie)).toBe("Show · Dubbed");
  });

  it("says when a file has gone, and why a queued one waits", () => {
    expect(downloadStatusText({ ...base, status: "done", missing: true })).toBe(
      "File no longer on the server",
    );
    expect(downloadStatusText({ ...base, status: "pending", error: "No connection" })).toBe(
      "Waiting: No connection",
    );
    expect(queueTitle([{ ...base, status: "pending", error: "Disk full" }])).toBe("In progress");
  });

  it("knows when a question no longer fits its row", () => {
    const fits = (kind: Parameters<typeof questionFits>[0]) =>
      (
        ["pending", "resolving", "downloading", "paused", "failed", "stopped", "done"] as const
      ).filter((status) => questionFits(kind, status));
    expect(fits("delete")).toEqual(["done"]);
    expect(fits("cancel")).toEqual(["pending", "resolving", "downloading", "paused"]);
    expect(fits("remove")).toEqual(["failed", "stopped"]);
  });

  it("asks about several downloads only as long as the question fits them", () => {
    const rows = (...statuses: Download["status"][]) =>
      statuses.map((status, i) => ({ ...base, id: i + 1, status }));
    const ids = (kind: Parameters<typeof stillAsked>[0], list: Download[], asked = [1, 2]) =>
      stillAsked(
        kind,
        rows("failed", "failed", "failed").filter((d) => asked.includes(d.id)),
        list,
      ).map((d) => d.id);
    expect(ids("remove", rows("failed", "stopped", "failed"))).toEqual([1, 2]);
    // Retried and finished on another device: removing it now would take the video along.
    expect(ids("remove", rows("done", "failed"))).toEqual([2]);
    expect(ids("delete", rows("done", "pending", "done"))).toEqual([1]);
    expect(ids("cancel", rows("paused", "done"))).toEqual([1]);
    expect(ids("remove", [])).toEqual([]);
  });

  it("carries rounding into the next unit", () => {
    expect(formatBytes(1048575)).toBe("1.0 MB");
    expect(formatBytes(1024)).toBe("1.0 KB");
    expect(formatBytes(1023)).toBe("1023 B");
    expect(formatBytes(1024 * 1024 * 1024 - 1)).toBe("1.0 GB");
    expect(formatBytes(102349)).toBe("100 KB");
  });

  it("formats time left without carrying to 60", () => {
    expect(formatEta(5)).toBe("5s");
    expect(formatEta(59)).toBe("59s");
    expect(formatEta(60)).toBe("1 min");
    expect(formatEta(90)).toBe("2 min");
    expect(formatEta(3599)).toBe("1 h");
    expect(formatEta(3600)).toBe("1 h");
    expect(formatEta(7199)).toBe("2 h");
    expect(formatEta(5400)).toBe("1 h 30 min");
    expect(formatEta(59.6)).toBe("1 min");
  });

  it("describes every status", () => {
    const at = (over: Partial<Download>) => downloadStatusText({ ...base, ...over });
    expect(at({ status: "pending" })).toBe("Queued");
    expect(at({ status: "resolving" })).toBe("Loading links…");
    expect(at({ status: "downloading", bytesTotal: 0, speed: 0, eta: null })).toBe("512 MB");
    expect(at({ status: "downloading", eta: 7199 })).toBe("512 MB of 2.0 GB · 5.0 MB/s · 2 h left");
    expect(at({ status: "paused" })).toBe("Paused · 512 MB");
    expect(at({ status: "paused", bytesDone: 0 })).toBe("Paused");
    expect(at({ status: "done" })).toBe("Downloaded · 512 MB");
    expect(at({ status: "done", bytesDone: 0 })).toBe("Downloaded");
    expect(at({ status: "failed" })).toBe("Failed");
    expect(at({ status: "failed", error: "No links" })).toBe("Failed: No links");
    expect(at({ status: "stopped" })).toBe("Stopped");
  });
});

describe("Downloads store", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(api.download).mockResolvedValue({ ...base, status: "pending" });
  });

  it("sends only the identifying fields, not the whole target", async () => {
    const target = {
      provider: "P",
      url: "u",
      data: "d",
      details: { episodes: [{ data: "e1" }, { data: "e2" }] },
      title: "Show",
    };
    await downloads.start(target);
    expect(api.download).toHaveBeenCalledWith({ provider: "P", url: "u", data: "d" });
  });

  it("adds the link id when one is chosen", async () => {
    const target = { provider: "P", url: "u", data: "d", extra: 1 };
    await downloads.start(target, "link-1");
    expect(api.download).toHaveBeenCalledWith({
      provider: "P",
      url: "u",
      data: "d",
      linkId: "link-1",
    });
  });

  it("keeps tools unknown when the status request fails, and retries", async () => {
    vi.mocked(api.status).mockRejectedValueOnce(new Error("offline"));
    await downloads.refreshTools();
    expect(downloads.tools).toBeNull();
    vi.mocked(api.status).mockResolvedValueOnce({ downloads: { enabled: true } } as never);
    await downloads.refreshTools();
    expect(downloads.tools).toEqual({ enabled: true });
  });

  it("reports whether an action went through", async () => {
    vi.mocked(api.downloadAction).mockResolvedValueOnce(undefined as never);
    expect(await downloads.action(base, "pause")).toBe(true);
    vi.mocked(api.downloadAction).mockRejectedValueOnce(new Error("no"));
    expect(await downloads.action(base, "pause")).toBe(false);
  });

  it("sends the ids of the rows an all-control acts on, and reports the outcome", async () => {
    vi.mocked(api.bulkDownloads).mockResolvedValueOnce({ changed: 2 });
    const rows = [base, { ...base, id: 2 }];
    expect(await downloads.bulk("pause", rows)).toBe(true);
    expect(api.bulkDownloads).toHaveBeenCalledWith("pause", [1, 2]);
    vi.mocked(api.bulkDownloads).mockRejectedValueOnce(new Error("no"));
    expect(await downloads.bulk("cancel", rows)).toBe(false);
    // Nothing to act on is not a request.
    vi.mocked(api.bulkDownloads).mockClear();
    expect(await downloads.bulk("resume", [])).toBe(true);
    expect(api.bulkDownloads).not.toHaveBeenCalled();
  });

  it("deletes a series' downloads one by one and stops at the first failure", async () => {
    const rows = [base, { ...base, id: 2 }, { ...base, id: 3 }];
    downloads.list = rows;
    vi.mocked(api.deleteDownload).mockClear();
    vi.mocked(api.deleteDownload)
      .mockResolvedValueOnce(undefined as never)
      .mockRejectedValueOnce(new Error("no"));
    expect(await downloads.removeMany(rows, true)).toBe(false);
    expect(api.deleteDownload).toHaveBeenCalledTimes(2);
    expect(api.deleteDownload).toHaveBeenCalledWith(1, true);
    // The one that went is gone from the list; the failed one and the untouched one stay.
    expect(downloads.list.map((d) => d.id)).toEqual([2, 3]);
    vi.mocked(api.deleteDownload).mockResolvedValue(undefined as never);
    expect(await downloads.removeMany(downloads.list, false)).toBe(true);
    expect(downloads.list).toEqual([]);
  });

  it("counts a row the server no longer has as removed", async () => {
    const rows = [base, { ...base, id: 2 }, { ...base, id: 3 }];
    downloads.list = rows;
    vi.mocked(api.deleteDownload)
      .mockResolvedValueOnce(undefined as never)
      .mockRejectedValueOnce(new ApiError("No download 2", 404))
      .mockResolvedValueOnce(undefined as never);
    expect(await downloads.removeMany(rows, true)).toBe(true);
    expect(api.deleteDownload).toHaveBeenCalledTimes(3);
    expect(downloads.list).toEqual([]);
    expect(toast.error).not.toHaveBeenCalled();

    downloads.list = [base];
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(new ApiError("No download 1", 404));
    expect(await downloads.remove(base, true)).toBe(true);
    expect(downloads.list).toEqual([]);

    downloads.list = [base];
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(new ApiError("Broken", 500));
    expect(await downloads.remove(base, true)).toBe(false);
    expect(downloads.list).toEqual([base]);
  });

  it("does what the question about one download asked", async () => {
    vi.mocked(api.deleteDownload).mockReset().mockResolvedValue(undefined);
    vi.mocked(api.downloadAction).mockReset().mockResolvedValue(undefined);
    vi.mocked(api.bulkDownloads).mockReset().mockResolvedValue({ changed: 1 });
    const done = { ...base, id: 7, status: "done" as const };

    // A finished one is deleted, with its files or without; the server doesn't clear finished rows.
    downloads.list = [done];
    expect(await downloads.answer("delete", done, true)).toBe(true);
    expect(api.deleteDownload).toHaveBeenLastCalledWith(7, true);
    expect(downloads.list).toEqual([]);
    downloads.list = [done];
    expect(await downloads.answer("delete", done, false)).toBe(true);
    expect(api.deleteDownload).toHaveBeenLastCalledWith(7, false);
    expect(api.bulkDownloads).not.toHaveBeenCalled();

    expect(await downloads.answer("cancel", base, true)).toBe(true);
    expect(api.downloadAction).toHaveBeenLastCalledWith(1, "cancel");

    // A failed one is only cleared: had it been retried and finished meanwhile, a delete would take the video.
    vi.mocked(api.deleteDownload).mockClear();
    const failed = { ...base, id: 8, status: "failed" as const };
    expect(await downloads.answer("remove", failed, true)).toBe(true);
    expect(api.bulkDownloads).toHaveBeenLastCalledWith("clear", [8]);
    expect(api.deleteDownload).not.toHaveBeenCalled();

    const report = vi.fn();
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(new Error("offline"));
    expect(await downloads.answer("delete", done, true, report)).toBe(false);
    expect(report).toHaveBeenCalledWith(new Error("offline"));
  });

  it("asks to replace a finished download in one request", async () => {
    downloads.list = [{ ...base, status: "done" }];
    await downloads.start({ provider: "P", url: "u", data: "d" }, "link-1", true);
    expect(api.download).toHaveBeenCalledWith({
      provider: "P",
      url: "u",
      data: "d",
      linkId: "link-1",
      replace: true,
    });
    expect(api.deleteDownload).not.toHaveBeenCalled();
  });

  it("discards a fetch that a newer change overtook", async () => {
    downloads.list = [base, { ...base, id: 2 }];
    let answer!: (list: Download[]) => void;
    vi.mocked(api.downloads).mockImplementationOnce(() => new Promise((r) => (answer = r)));
    const fetched = downloads.refresh();
    await downloads.remove(base, false);
    // Taken before the removal, so it still has the removed row.
    answer([base, { ...base, id: 2 }]);
    await fetched;
    expect(downloads.list.map((d) => d.id)).toEqual([2]);
  });

  it("keeps a newer streamed row over an older response", async () => {
    const streamed: Download = { ...base, status: "failed", updated: 20 };
    downloads.list = [streamed];
    vi.mocked(api.download).mockResolvedValueOnce({ ...base, status: "pending", updated: 10 });
    await downloads.start({ provider: "P", url: "u", data: "d" });
    expect(downloads.list).toEqual([streamed]);
  });

  it("keeps the note that a download waits for room, which came before the response", async () => {
    const waiting: Download = {
      ...base,
      status: "pending",
      error: "Not enough disk space",
      updated: 10,
    };
    downloads.list = [waiting];
    vi.mocked(api.download).mockResolvedValueOnce({ ...base, status: "pending", updated: 10 });
    await downloads.start({ provider: "P", url: "u", data: "d" });
    expect(downloads.list).toEqual([waiting]);
  });

  it("refetches after a change only when the stream isn't delivering it", async () => {
    vi.mocked(api.downloadAction).mockResolvedValue(undefined as never);
    const release = downloads.use();
    await downloads.action(base, "pause");
    expect(api.downloads).not.toHaveBeenCalled();
    downloads.connected = false;
    await downloads.action(base, "pause");
    expect(api.downloads).toHaveBeenCalledTimes(1);
    release();
    downloads.connected = true;
    await downloads.action(base, "pause");
    expect(api.downloads).toHaveBeenCalledTimes(2);
  });

  it("refetches after clearing even with the stream up", async () => {
    vi.mocked(api.bulkDownloads).mockResolvedValueOnce({ changed: 1 });
    const release = downloads.use();
    await downloads.bulk("clear", [{ ...base, status: "failed" }]);
    expect(api.downloads).toHaveBeenCalledTimes(1);
    release();
  });

  it("says where a running download comes from when another source is picked", async () => {
    downloads.list = [{ ...base, source: "Alpha" }];
    vi.mocked(api.download).mockResolvedValue({ ...base, source: "Alpha" });
    const say = vi.fn();
    await downloads.start({ provider: "P", url: "u", data: "d" }, "link-2", false, say);
    expect(say).toHaveBeenCalledWith(
      "Already downloading from Alpha. Stop it first to switch.",
      false,
    );
    expect(toast.show).not.toHaveBeenCalled();
    await downloads.start({ provider: "P", url: "u", data: "d" });
    expect(toast.show).toHaveBeenLastCalledWith(
      "Already queued",
      false,
      expect.anything(),
      expect.anything(),
    );
  });

  it("has the toast after all when whoever asked has gone", async () => {
    vi.mocked(api.download).mockResolvedValue({ ...base, status: "pending" });
    await downloads.start({ provider: "P", url: "u", data: "d" }, "link-1", false, () => false);
    expect(toast.show).toHaveBeenCalledWith(
      "Downloading on the server",
      false,
      expect.anything(),
      expect.anything(),
    );
  });

  it("lets a source be picked unless the download is running", () => {
    const allowed = (status?: Download["status"]) =>
      canChooseSource(status ? { ...base, status } : undefined);
    expect([allowed(), allowed("pending"), allowed("paused"), allowed("failed")]).toEqual(
      Array(4).fill(true),
    );
    expect(allowed("done")).toBe(true);
    expect([allowed("resolving"), allowed("downloading")]).toEqual([false, false]);
  });

  it("gives a failure to whoever asked, without a toast", async () => {
    downloads.list = [base, { ...base, id: 2 }];
    const no = new Error("no");
    const report = vi.fn();
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(no);
    expect(await downloads.remove(base, true, report)).toBe(false);
    vi.mocked(api.downloadAction).mockRejectedValueOnce(no);
    expect(await downloads.action(base, "cancel", report)).toBe(false);
    vi.mocked(api.bulkDownloads).mockRejectedValueOnce(no);
    expect(await downloads.bulk("clear", [base], report)).toBe(false);
    expect(report.mock.calls).toEqual([[no], [no], [no]]);
    vi.mocked(api.deleteDownload)
      .mockResolvedValueOnce(undefined as never)
      .mockRejectedValueOnce(no);
    expect(await downloads.removeMany(downloads.list, true, report)).toBe(false);
    expect(report.mock.lastCall![0].message).toBe("Deleted 1 of 2 before it failed: no");
    vi.mocked(api.download).mockRejectedValueOnce(no);
    const say = vi.fn();
    await downloads.start({ provider: "P", url: "u", data: "d" }, "l", false, say);
    expect(say).toHaveBeenCalledWith("no", true);
    expect(toast.error).not.toHaveBeenCalled();
    expect(toast.show).not.toHaveBeenCalled();
  });

  it("is busy while the server looks for its tools, and says what is still missing", async () => {
    let answer!: (t: Awaited<ReturnType<typeof api.downloadTools>>) => void;
    vi.mocked(api.downloadTools).mockImplementationOnce(() => new Promise((r) => (answer = r)));
    const checking = downloads.recheckTools();
    expect(downloads.checking).toBe(true);
    await downloads.recheckTools();
    expect(api.downloadTools).toHaveBeenCalledTimes(1);
    answer({ enabled: true, aria2c: "1" });
    await checking;
    expect(downloads.checking).toBe(false);
    expect(toast.show).toHaveBeenCalledWith(
      "Still not installed on the server: yt-dlp, ffmpeg",
      true,
    );
    toast.show.mockClear();
    vi.mocked(api.downloadTools).mockResolvedValueOnce({
      enabled: true,
      ytDlp: "1",
      aria2c: "1",
      ffmpeg: "1",
    });
    await downloads.recheckTools();
    expect(downloads.available).toBe(true);
    expect(toast.show).not.toHaveBeenCalled();
  });

  it("checks the tools again when the stream comes back", async () => {
    downloads.tools = { enabled: true, ytDlp: "1", aria2c: "1" };
    vi.mocked(api.status).mockResolvedValue({ downloads: { enabled: true } } as never);
    downloads.streamUp(true);
    expect(api.status).not.toHaveBeenCalled();
    downloads.streamUp(false);
    downloads.streamUp(true);
    await vi.waitFor(() => expect(downloads.tools).toEqual({ enabled: true }));
  });

  /** Queues three episodes, holding the second request until `release`; `during` runs while it is out. */
  async function interrupted(during: () => unknown, list: Download[] = []) {
    downloads.list = list;
    let release!: () => void;
    const held = new Promise<void>((r) => (release = r));
    vi.mocked(api.download).mockImplementation(async ({ data }) => {
      if (data === "b") await held;
      return { ...base, id: data.charCodeAt(0), data, status: "pending" };
    });
    const queuing = downloads.startMany({ provider: "P", url: "u" }, ["a", "b", "c"]);
    await vi.waitFor(() => expect(api.download).toHaveBeenCalledTimes(2));
    const done = during();
    release();
    await Promise.all([queuing, done]);
    expect(api.download).toHaveBeenCalledTimes(2);
    expect(downloads.bulkBusy).toBe(false);
    expect(downloads.isStarting("P", "c")).toBe(false);
  }

  it("stops queuing on request and says how many were queued", async () => {
    await interrupted(() => downloads.stopQueuing());
    expect(toast.show).toHaveBeenCalledWith(
      "Stopped queuing. Queued 2 of 3 episodes",
      false,
      expect.anything(),
    );
  });

  it.each(["cancel", "pause"] as const)(
    "stops queuing and takes the request in flight along on %s all",
    async (action) => {
      vi.mocked(api.bulkDownloads).mockResolvedValueOnce({ changed: 2 });
      // "a" is in the list by now, and is all that could have been asked about.
      await interrupted(() => downloads.bulk(action, [{ ...base, id: 97 }]));
      expect(api.bulkDownloads).toHaveBeenCalledWith(action, [97, 98]);
    },
  );

  it("leaves the request in flight alone when only some rows are stopped", async () => {
    vi.mocked(api.bulkDownloads).mockResolvedValueOnce({ changed: 1 });
    const other = { ...base, id: 5, data: "x" };
    await interrupted(
      () => downloads.bulk("cancel", [other]),
      [other, { ...base, id: 6, data: "y" }],
    );
    expect(api.bulkDownloads).toHaveBeenCalledWith("cancel", [5]);
  });

  it("says which title is being queued", async () => {
    downloads.list = [];
    const seen: unknown[] = [];
    vi.mocked(api.download).mockImplementation(async ({ data }) => {
      seen.push({ ...downloads.progress });
      return { ...base, data };
    });
    await downloads.startMany({ provider: "P", url: "u" }, ["a", "b"]);
    expect(seen).toEqual([
      { provider: "P", url: "u", done: 0, total: 2 },
      { provider: "P", url: "u", done: 1, total: 2 },
    ]);
    expect(downloads.progress).toBeNull();
  });
});

describe("bulkTargets", () => {
  const rows = (
    ["pending", "resolving", "downloading", "paused", "failed", "stopped", "done"] as const
  ).map((status, i) => ({ ...base, id: i + 1, status }));
  const ids = (a: Parameters<typeof bulkTargets>[1]) => bulkTargets(rows, a).map((d) => d.status);

  it("picks the statuses each control applies to", () => {
    expect(ids("pause")).toEqual(["pending", "resolving", "downloading"]);
    expect(ids("resume")).toEqual(["paused"]);
    expect(ids("retry")).toEqual(["failed", "stopped"]);
    expect(ids("cancel")).toEqual(["pending", "resolving", "downloading", "paused"]);
    expect(ids("clear")).toEqual(["failed", "stopped"]);
  });
});

const inState = (...statuses: Download["status"][]) =>
  statuses.map((status, id) => ({ ...base, id, status }));

describe("bulkActions", () => {
  it("offers only what would change something, with stopping last", () => {
    expect(bulkActions(inState("paused", "failed")).map((a) => a.action)).toEqual([
      "resume",
      "retry",
      "clear",
      "cancel",
    ]);
    expect(bulkActions(inState("downloading")).map((a) => a.action)).toEqual(["pause", "cancel"]);
    expect(bulkActions(inState("done"))).toEqual([]);
  });
});

describe("queueTitle", () => {
  it("only says in progress when nothing has failed or stopped", () => {
    expect(queueTitle(inState("downloading", "pending", "paused"))).toBe("In progress");
    expect(queueTitle(inState("failed", "failed"))).toBe("Failed");
    expect(queueTitle(inState("stopped"))).toBe("Stopped");
    expect(queueTitle(inState("failed", "stopped"))).toBe("Failed or stopped");
    expect(queueTitle(inState("paused", "failed"))).toBe("Not finished");
  });
});

describe("rowLabel", () => {
  it("says Movie instead of repeating the title", () => {
    const movie = { ...base, title: "Dune", season: null, episode: null, episodeName: null };
    expect(rowLabel(movie)).toBe("Movie");
    expect(rowLabel({ ...movie, episodeName: "Dune" })).toBe("Movie");
    expect(rowLabel({ ...movie, episodeName: "Director's cut" })).toBe("Director's cut");
    expect(rowLabel({ ...movie, season: 1, episode: 2, episodeName: "Two" })).toBe("S1 E2 · Two");
  });
});
