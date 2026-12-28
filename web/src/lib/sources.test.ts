import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { streamLinks } from "./api";
import { downloads } from "./downloads.svelte";
import { sources, type SourceList } from "./sources.svelte";
import type { Download, Link } from "./types";
import { webPlayer } from "./web-player.svelte";

const closed = vi.hoisted(() => [] as string[]);
const reachable = vi.hoisted(() => vi.fn(async () => true));
vi.mock("./api", () => ({
  api: { reachable },
  ApiError: Error,
  streamLinks: vi.fn((_: string, data: string) => () => closed.push(data)),
}));
vi.mock("./cast.svelte", () => ({ cast: {} }));
vi.mock("./player.svelte", () => ({ player: {} }));
vi.mock("./play-target.svelte", () => ({ playTarget: {} }));
vi.mock("./toast.svelte", () => ({ toasts: {} }));
const playing = vi.hoisted(() => vi.fn(() => false));
const onSubtitleArrived = vi.hoisted(() => vi.fn());
vi.mock("./web-player.svelte", () => ({
  webPlayer: { current: null, list: null, playing, onSubtitleArrived },
}));

const target = { provider: "P", url: "u", data: "d", title: "Show", label: null };
const row = { id: 1, provider: "P", data: "d", status: "done", updated: 1 } as Download;

/** Answers the latest stream with links from these sources. */
function answer(...names: string[]) {
  const handlers = vi.mocked(streamLinks).mock.lastCall![2];
  for (const source of names) handlers.link({ id: source, source } as Link);
  handlers.done();
}
const loads = () => vi.mocked(streamLinks).mock.calls.length;

describe("loading links again for a download", () => {
  beforeEach(() => {
    downloads.list = [];
    downloads.loaded = true;
    webPlayer.current = null;
    playing.mockReturnValue(false);
    // Forgets the previous test's list.
    sources.load({ ...target, data: "other" });
    vi.mocked(streamLinks).mockClear();
  });

  it("loads again once a download has finished, and not while its link is there", () => {
    sources.load(target);
    answer("Alpha");
    sources.load(target);
    expect(loads()).toBe(1);
    downloads.list = [row];
    sources.load(target);
    expect(loads()).toBe(2);
    answer("Downloaded", "Alpha");
    sources.load(target);
    expect(loads()).toBe(2);
  });

  it.each([
    ["was removed", []],
    ["lost its file", [{ ...row, missing: true }]],
    ["is being replaced", [{ ...row, status: "downloading" as const }]],
  ])("loads again when the download %s", (_, list) => {
    downloads.list = [row];
    sources.load(target);
    answer("Downloaded", "Alpha");
    downloads.list = list;
    sources.load(target);
    expect(loads()).toBe(2);
  });

  it("asks only once for a link the server doesn't offer", () => {
    sources.load(target);
    answer("Alpha");
    downloads.list = [row];
    sources.load(target);
    answer("Alpha");
    sources.load(target);
    sources.load(target);
    expect(loads()).toBe(2);
  });

  it("keeps the list while the download list hasn't arrived", () => {
    downloads.loaded = false;
    sources.load(target);
    answer("Downloaded");
    sources.load(target);
    expect(loads()).toBe(1);
  });

  it("leaves the list of what the browser is playing alone", () => {
    sources.load(target);
    answer("Alpha");
    downloads.list = [row];
    playing.mockReturnValue(true);
    webPlayer.current = { id: "Alpha" } as Link;
    sources.load(target);
    expect(loads()).toBe(1);
    // Starting it over drops the current link first, and gets the new list.
    webPlayer.current = null;
    sources.load(target);
    expect(loads()).toBe(2);
  });
});

describe("an answer that breaks off", () => {
  const lose = () => vi.mocked(streamLinks).mock.lastCall![2].lost!();
  const list = () => sources.list!;
  beforeEach(() => {
    vi.useFakeTimers();
    downloads.list = [];
    sources.load({ ...target, data: "other" });
    vi.mocked(streamLinks).mockClear();
    reachable.mockReset().mockResolvedValue(true);
    sources.load(target);
  });
  afterEach(() => void vi.useRealTimers());

  it("is asked for again, once", async () => {
    vi.mocked(streamLinks).mock.lastCall![2].link({ id: "a" } as Link);
    lose();
    await vi.advanceTimersByTimeAsync(0);
    expect([loads(), list().done, list().links.length]).toEqual([2, false, 0]);
    lose();
    await vi.advanceTimersByTimeAsync(60_000);
    expect([loads(), list().done, list().error]).toEqual([2, true, "Couldn't load the links"]);
    // The viewer may try again.
    sources.load(target, true);
    answer("Alpha");
    expect([loads(), list().done, list().error]).toEqual([3, true, null]);
  });

  it("waits for a server that is away", async () => {
    reachable.mockResolvedValue(false);
    lose();
    await vi.advanceTimersByTimeAsync(60_000);
    expect([loads(), list().away, list().done]).toEqual([1, true, false]);
    reachable.mockResolvedValue(true);
    await vi.advanceTimersByTimeAsync(15_000);
    expect([loads(), list().away]).toEqual([2, false]);
    answer("Alpha");
    expect(list().links.map((l) => l.id)).toEqual(["Alpha"]);
  });

  it("is forgotten once the episode was left", async () => {
    reachable.mockResolvedValue(false);
    lose();
    await vi.advanceTimersByTimeAsync(3000);
    sources.load({ ...target, data: "next" });
    reachable.mockResolvedValue(true);
    await vi.advanceTimersByTimeAsync(60_000);
    expect(vi.mocked(streamLinks).mock.calls.map((c) => c[1])).toEqual(["d", "next"]);
  });
});

describe("the lists of the sheet and the browser player", () => {
  const a = { ...target, data: "a" };
  const b = { ...target, data: "b" };
  /** The player opens an episode, as `WebPlayer.listSources` does. */
  function open(t: typeof target) {
    const before = webPlayer.list;
    webPlayer.list = sources.listFor(t);
    sources.release(before);
    return webPlayer.list;
  }
  beforeEach(() => {
    downloads.list = [];
    webPlayer.list = null;
    sources.list = null;
    closed.length = 0;
    vi.mocked(streamLinks).mockClear();
    onSubtitleArrived.mockClear();
  });

  it("are the same for the same episode", () => {
    const list = open(a);
    sources.show(a);
    expect(sources.list).toBe(list);
    expect(loads()).toBe(1);
    // Loading it again keeps it that way.
    sources.load(a, true);
    expect(sources.list).toBe(list);
    expect(vi.mocked(streamLinks).mock.lastCall![3]).toBe(true);
  });

  it("are separate for different ones", () => {
    const list = open(a);
    answer("Alpha");
    sources.show(b);
    answer("Beta");
    expect(list.links.map((l) => l.id)).toEqual(["Alpha"]);
    expect(sources.links.map((l) => l.id)).toEqual(["Beta"]);
  });

  it("go on loading until neither needs them", () => {
    open(a);
    sources.show(b);
    sources.show(a);
    expect(closed).toEqual(["b"]);
    open(b);
    // Loading "b" anew stops nothing, and the sheet still has "a".
    expect(closed).toEqual(["b"]);
    sources.show(b);
    expect(closed).toEqual(["b", "a"]);
  });

  it("open to pick a download without asking the server again, and back to play", () => {
    const list = open(a);
    answer("Alpha");
    sources.chooseDownload(a);
    expect([sources.open, sources.purpose, sources.list]).toEqual([true, "download", list]);
    expect(loads()).toBe(1);
    sources.show(a);
    expect(sources.purpose).toBe("play");
  });

  it("tell the player only about its own subtitles", () => {
    const subtitle = () =>
      vi.mocked(streamLinks).mock.lastCall![2].subtitle({ id: "s", lang: "English", url: "" });
    open(a);
    subtitle();
    expect(onSubtitleArrived).toHaveBeenCalledTimes(1);
    sources.show(b);
    subtitle();
    expect(onSubtitleArrived).toHaveBeenCalledTimes(1);
  });

  it("each remember the subtitles ticked for their episode", () => {
    open(a);
    sources.show(a);
    sources.chosenSubs = ["s1"];
    sources.show(b);
    expect(sources.chosenSubs).toEqual([]);
    sources.show(a);
    expect(sources.chosenSubs).toEqual(["s1"]);
    (sources.list as SourceList).load();
    expect(sources.chosenSubs).toEqual([]);
  });
});
