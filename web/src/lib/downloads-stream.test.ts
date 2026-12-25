import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { api, ApiError, streamDownloads } from "./api";
import type { Download } from "./types";

class FakeEventSource {
  static CLOSED = 2;
  static all: FakeEventSource[] = [];
  readyState = 1;
  onopen?: () => void;
  onerror?: () => void;
  private listeners = new Map<string, (e: { data: string }) => void>();
  constructor(readonly url: string) {
    FakeEventSource.all.push(this);
  }
  addEventListener(type: string, fn: (e: { data: string }) => void) {
    this.listeners.set(type, fn);
  }
  emit(type: string, data = "{}") {
    this.listeners.get(type)?.({ data });
  }
  close() {
    this.readyState = FakeEventSource.CLOSED;
  }
  /** The browser giving up, as on an HTTP error. */
  fail() {
    this.close();
    this.onerror?.();
  }
}

const row = (id: number, position = id, status = "pending") =>
  ({ id, position, status }) as Download;
const latest = () => FakeEventSource.all.at(-1)!;
const json = JSON.stringify;

describe("streamDownloads", () => {
  beforeEach(() => {
    vi.useFakeTimers();
    FakeEventSource.all = [];
    vi.stubGlobal("EventSource", FakeEventSource);
  });
  afterEach(() => {
    vi.restoreAllMocks();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it("stays on a connection that keeps pinging", () => {
    const up = vi.fn();
    const stop = streamDownloads(() => {}, up);
    FakeEventSource.all[0].onopen?.();
    for (let i = 0; i < 10; i++) {
      vi.advanceTimersByTime(15_000);
      FakeEventSource.all[0].emit("ping");
    }
    expect(FakeEventSource.all).toHaveLength(1);
    expect(up.mock.calls).toEqual([[true]]);
    stop();
  });

  it("applies changes to its own list and hands over the whole of it, in order", () => {
    const seen: [number, string][][] = [];
    const stop = streamDownloads((list) => seen.push(list.map((d) => [d.id, d.status])));
    expect(latest().url).toContain("delta=1");
    latest().emit("downloads", json([row(1), row(2)]));
    latest().emit("changes", json({ rows: [row(3, 0), row(2, 2, "done")], removed: [] }));
    latest().emit("changes", json({ rows: [], removed: [1] }));
    // A later whole list replaces everything.
    latest().emit("downloads", json([row(5, 1), row(4, 1)]));
    expect(seen.slice(1)).toEqual([
      [
        [3, "pending"],
        [1, "pending"],
        [2, "done"],
      ],
      [
        [3, "pending"],
        [2, "done"],
      ],
      [
        [4, "pending"],
        [5, "pending"],
      ],
    ]);
    stop();
  });

  it.each([
    ["can't be parsed", "{"],
    ["can't be applied", "{}"],
  ])("reopens when a change %s", (_, data) => {
    const up = vi.fn();
    const onList = vi.fn();
    const stop = streamDownloads(onList, up);
    latest().emit("downloads", json([row(1)]));
    latest().emit("changes", data);
    expect(up).toHaveBeenLastCalledWith(false);
    vi.advanceTimersByTime(1000);
    expect(FakeEventSource.all).toHaveLength(2);
    expect(onList).toHaveBeenCalledTimes(1);
    stop();
  });

  it("reopens rather than apply changes to a list it couldn't read", () => {
    const onList = vi.fn();
    const stop = streamDownloads(onList);
    latest().emit("downloads", json([row(1)]));
    latest().emit("downloads", "[");
    latest().emit("changes", json({ rows: [row(2)], removed: [] }));
    vi.advanceTimersByTime(1000);
    expect(FakeEventSource.all).toHaveLength(2);
    expect(onList).toHaveBeenCalledTimes(1);
    stop();
  });

  it("asks why the server closed the stream, once for each outage", async () => {
    const fetched = vi.spyOn(api, "downloads").mockRejectedValue(new ApiError("Sign in", 401));
    const stop = streamDownloads(() => {});
    for (let i = 0; i < 4; i++) {
      latest().fail();
      await vi.advanceTimersByTimeAsync(15_000);
    }
    expect(fetched).toHaveBeenCalledTimes(1);
    latest().onopen?.();
    latest().fail();
    expect(fetched).toHaveBeenCalledTimes(2);
    stop();
  });

  it("asks again while nothing answers for the server", async () => {
    const fetched = vi.spyOn(api, "downloads").mockRejectedValue(new ApiError("Bad gateway", 502));
    const stop = streamDownloads(() => {});
    latest().fail();
    await vi.advanceTimersByTimeAsync(1000);
    latest().fail();
    expect(fetched).toHaveBeenCalledTimes(2);
    stop();
  });

  it("leaves a retry the browser is making alone", () => {
    const fetched = vi.spyOn(api, "downloads");
    const stop = streamDownloads(() => {});
    latest().readyState = 0;
    latest().onerror?.();
    expect(fetched).not.toHaveBeenCalled();
    stop();
  });

  it("replaces a connection that went silent", () => {
    const up = vi.fn();
    const stop = streamDownloads(() => {}, up);
    FakeEventSource.all[0].onopen?.();
    vi.advanceTimersByTime(42_000);
    expect(up.mock.calls).toEqual([[true], [false]]);
    expect(FakeEventSource.all).toHaveLength(2);
    expect(FakeEventSource.all[0].readyState).toBe(FakeEventSource.CLOSED);
    stop();
    vi.advanceTimersByTime(120_000);
    expect(FakeEventSource.all).toHaveLength(2);
  });
});
