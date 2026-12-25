import { beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { streamLinks } from "./api";
import { downloads } from "./downloads.svelte";
import { sources } from "./sources.svelte";
import type { Download, Link } from "./types";
import { webPlayer } from "./web-player.svelte";

vi.mock("./api", () => ({ api: {}, ApiError: Error, streamLinks: vi.fn(() => () => {}) }));
vi.mock("./cast.svelte", () => ({ cast: {} }));
vi.mock("./player.svelte", () => ({ player: {} }));
vi.mock("./play-target.svelte", () => ({ playTarget: {} }));
vi.mock("./toast.svelte", () => ({ toasts: {} }));
const playing = vi.hoisted(() => vi.fn(() => false));
vi.mock("./web-player.svelte", () => ({
  webPlayer: { current: null, playing, onSubtitleArrived: () => {} },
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
