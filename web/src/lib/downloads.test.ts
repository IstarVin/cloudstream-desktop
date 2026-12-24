import { beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { api, ApiError } from "./api";
import { toasts } from "./toast.svelte";
import {
  bulkActions,
  bulkTargets,
  downloadFraction,
  downloadLabel,
  downloads,
  downloadStatusText,
  formatBytes,
  formatEta,
  queueTitle,
  rowLabel,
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
    downloads: vi.fn(() => Promise.reject(new Error("offline"))),
  },
  streamDownloads: vi.fn(() => () => {}),
}));
vi.mock("./toast.svelte", () => ({ toasts: { show: vi.fn(), error: vi.fn() } }));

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

  it("describes progress", () => {
    expect(downloadStatusText(base)).toBe("512 MB of 2.0 GB · 5.0 MB/s · 5 min left");
    expect(downloadFraction(base)).toBe(0.25);
    expect(downloadFraction({ ...base, bytesTotal: 0 })).toBeNull();
    expect(downloadFraction({ ...base, status: "done" })).toBe(1);
    expect(downloadStatusText({ ...base, status: "failed", error: "No links" })).toBe(
      "Failed: No links",
    );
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
    expect(toasts.error).not.toHaveBeenCalled();

    downloads.list = [base];
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(new ApiError("No download 1", 404));
    expect(await downloads.remove(base, true)).toBe(true);
    expect(downloads.list).toEqual([]);

    downloads.list = [base];
    vi.mocked(api.deleteDownload).mockRejectedValueOnce(new ApiError("Broken", 500));
    expect(await downloads.remove(base, true)).toBe(false);
    expect(downloads.list).toEqual([base]);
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
