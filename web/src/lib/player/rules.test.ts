import { describe, expect, it } from "vite-plus/test";
import type { Link } from "../types";
import {
  autoPick,
  autoPickAudible,
  currentSkip,
  endedEarly,
  LINK_TTL_MS,
  MAX_SILENT_LINKS,
  orderSubtitles,
  playsSilently,
  sameSource,
  scrubPosition,
  shouldRenewLinks,
  skipShown,
  subtitleMatchesSource,
} from "./rules";

const link = (id: string, quality: number, extra: Partial<Link> = {}): Link => ({
  id,
  source: id,
  name: id,
  quality,
  qualityLabel: `${quality}p`,
  type: "M3U8",
  drm: false,
  playable: true,
  proxied: false,
  host: "example.com",
  order: 0,
  score: 0.5,
  successes: 0,
  failures: 0,
  ...extra,
});

describe("autoPick", () => {
  it("waits while links resolve below the auto-play priority", () => {
    expect(autoPick([link("a", 360)], undefined, new Set(), new Set(), false, false)).toBeNull();
  });

  it("takes the best link once all are in", () => {
    const picked = autoPick(
      [link("a", 360), link("b", 1080)],
      undefined,
      new Set(),
      new Set(),
      true,
      false,
    );
    expect(picked).toMatchObject({ id: "b" });
  });

  it("skips tried links on fallback and reports when none are left", () => {
    const links = [link("a", 1080), link("b", 720)];
    expect(autoPick(links, undefined, new Set(["a"]), new Set(["a"]), false, true)).toMatchObject({
      id: "b",
    });
    expect(autoPick(links, undefined, new Set(), new Set(["a", "b"]), true, true)).toBe("none");
  });
});

describe("expired links", () => {
  const old = LINK_TTL_MS + 1;

  it("resolves an old list again when its link played before, or is the last one", () => {
    expect(shouldRenewLinks(old, true, true)).toBe(true);
    expect(shouldRenewLinks(old, false, false)).toBe(true);
    expect(shouldRenewLinks(old, false, true)).toBe(false);
  });

  it("goes on through a fresh list", () => {
    expect(shouldRenewLinks(LINK_TTL_MS, true, false)).toBe(false);
    expect(shouldRenewLinks(0, false, false)).toBe(false);
  });

  it("knows the same source's file by its name and quality, not its id", () => {
    const before = link("l1", 1080, { source: "Alpha", name: "Alpha HD" });
    expect(sameSource(before, { ...before, id: "l9", order: 4 })).toBe(true);
    expect(sameSource(before, { ...before, quality: 720 })).toBe(false);
    expect(sameSource(before, { ...before, name: "Alpha SD" })).toBe(false);
  });
});

describe("silent links", () => {
  const from = (id: string, source: string, quality: number) => link(id, quality, { source });
  const links = [from("a1", "A", 2160), from("a2", "A", 1080), from("b1", "B", 480)];
  const pick = (tried: string[], done: boolean, silent = ["A"], count = 1) =>
    autoPickAudible(links, undefined, new Set(), new Set(tried), done, true, {
      sources: new Set(silent),
      links: count,
    });

  it("changes nothing while no link was silent", () => {
    expect(pick([], true, [], 0)).toMatchObject({ id: "a1" });
  });

  it("prefers other sources, then the silent source's other links once all are in", () => {
    expect(pick(["a1"], false)).toMatchObject({ id: "b1" });
    expect(pick(["a1", "b1"], false)).toBeNull();
    expect(pick(["a1", "b1"], true)).toMatchObject({ id: "a2" });
    expect(pick(["a1", "a2", "b1"], true)).toBe("none");
  });

  it("gives up after a few", () => {
    expect(pick(["a1"], true, ["A"], MAX_SILENT_LINKS)).toBe("none");
  });

  it("needs a decoded picture and no decoded audio", () => {
    const counts = (audio?: number, video?: number) => ({
      webkitAudioDecodedByteCount: audio,
      webkitVideoDecodedByteCount: video,
    });
    expect(playsSilently(counts(0, 9900))).toBe(true);
    expect(playsSilently(counts(12453, 9921))).toBe(false);
    expect(playsSilently(counts(0, 0))).toBe(false);
    expect(playsSilently(counts())).toBe(false);
  });
});

describe("subtitles", () => {
  it("matches source labels", () => {
    expect(subtitleMatchesSource("English (Reanime)", "Reanime", "Reanime 1080p")).toBe(true);
    expect(subtitleMatchesSource("English (Rea)", "Reanime", "Reanime")).toBe(false);
    expect(subtitleMatchesSource("English", "Reanime", "Reanime")).toBe(false);
  });

  it("puts the link's own subtitles first, the rest once done", () => {
    const subs = [
      { id: "1", lang: "English", url: "" },
      { id: "2", lang: "English (Foo)", url: "" },
    ];
    const l = link("Foo", 720);
    expect(orderSubtitles(subs, l, false).map((s) => s.id)).toEqual(["2"]);
    expect(orderSubtitles(subs, l, true).map((s) => s.id)).toEqual(["2", "1"]);
  });

  it("puts English first, then the link's own subtitles within each group", () => {
    const subs = [
      { id: "1", lang: "French (Foo)", url: "" },
      { id: "2", lang: "English (Bar)", url: "" },
      { id: "3", lang: "English (Foo)", url: "" },
    ];
    expect(orderSubtitles(subs, link("Foo", 720), true).map((s) => s.id)).toEqual(["3", "2", "1"]);
  });
});

describe("currentSkip", () => {
  it("ignores the last second of a range", () => {
    const r = { type: "op" as const, start: 10, end: 100 };
    expect(currentSkip([r], 50)).toBe(r);
    expect(currentSkip([r], 99.5)).toBeNull();
  });
});

describe("skipShown", () => {
  it("leaves the picture once its time has run out, and comes back with the controls", () => {
    expect(skipShown(false, false, false)).toBe(true);
    expect(skipShown(true, false, false)).toBe(false);
    expect(skipShown(true, true, false)).toBe(true);
  });

  it("stays while the pointer or the focus is on it", () => {
    expect(skipShown(true, false, true)).toBe(true);
  });
});

describe("endedEarly", () => {
  it("is an end long before the length, when that is known", () => {
    expect(endedEarly(300, 1400)).toBe(true);
    expect(endedEarly(1300, 1400)).toBe(false);
    expect(endedEarly(300, 0)).toBe(false);
  });
});

describe("scrubPosition", () => {
  it("moves up to three minutes for a full-width drag", () => {
    expect(scrubPosition(600, 1, 1440)).toBe(780);
    expect(scrubPosition(10, -1, 1440)).toBe(0);
    expect(scrubPosition(0, 0.5, 1440)).toBeCloseTo(0.5 ** 1.6 * 180);
  });

  it("moves as far as the chosen reach, within the video", () => {
    expect(scrubPosition(600, 1, 1440, 30)).toBe(630);
    expect(scrubPosition(600, -1, 1440, 600)).toBe(0);
    expect(scrubPosition(0, 1, 60, 600)).toBe(60);
  });

  it("moves through the whole video with a reach of 0", () => {
    expect(scrubPosition(0, 1, 7200, 0)).toBe(7200);
    expect(scrubPosition(7200, -1, 7200, 0)).toBe(0);
    expect(scrubPosition(0, 0.5, 7200, 0)).toBeCloseTo(0.5 ** 1.6 * 7200);
  });
});
