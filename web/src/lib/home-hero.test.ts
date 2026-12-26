import { describe, expect, it } from "vite-plus/test";
import {
  hasPictures,
  heroCandidates,
  heroHeight,
  heroMeta,
  heroPicture,
  isLandscape,
  keyStep,
  notePictures,
  stepPage,
  swipeStep,
} from "./home-hero";
import type { HomePage, SearchItem } from "./types";

const item = (url: string): SearchItem => ({
  provider: "Demo",
  url,
  name: url,
  type: "Movie",
  poster: null,
});
const row = (name: string, urls: string[]) => ({
  name,
  horizontal: false,
  items: urls.map(item),
});

describe("hero height", () => {
  it("fills most of a phone but leaves Continue watching in view", () => {
    expect(heroHeight(390, 844, 78)).toBe(548);
    expect(heroHeight(390, 1400, 78)).toBe(760);
    expect(heroHeight(360, 640, 78)).toBe(344);
    expect(heroHeight(360, 500, 78)).toBe(280);
  });

  it("follows the width of larger windows", () => {
    expect(heroHeight(600, 900, 78)).toBe(348);
    expect(heroHeight(800, 900, 78)).toBe(380);
    expect(heroHeight(840, 900, 78)).toBe(386);
    expect(heroHeight(899, 900, 78)).toBe(414);
  });

  it("takes the source row's room on a wide window that is high enough", () => {
    expect(heroHeight(900, 900, 0)).toBe(494);
    expect(heroHeight(1100, 900, 0)).toBe(500);
    expect(heroHeight(1200, 900, 0)).toBe(520);
    expect(heroHeight(2560, 1440, 0)).toBe(520);
    expect(heroHeight(1400, 800, 0)).toBe(480);
    expect(heroHeight(1400, 700, 0)).toBe(440);
  });

  it("is a share of a low window, whatever its width", () => {
    expect(heroHeight(900, 400, 0)).toBe(240);
    expect(heroHeight(390, 300, 78)).toBe(220);
  });
});

describe("hero candidates", () => {
  it("takes the first five distinct titles of the first row that has any", () => {
    const page: HomePage = {
      rows: [row("Empty", []), row("New", ["a", "a", "b", "c", "d", "e", "f"]), row("Old", ["g"])],
      hasNext: false,
    };
    expect(heroCandidates(page).map((i) => i.url)).toEqual(["a", "b", "c", "d", "e"]);
  });

  it("has none without a page or titles", () => {
    expect(heroCandidates(undefined)).toEqual([]);
    expect(heroCandidates({ rows: [row("Empty", [])], hasNext: false })).toEqual([]);
  });
});

describe("hero meta line", () => {
  const details = {
    type: "Movie",
    kind: "movie",
    tags: ["Drama", "Crime"],
    duration: 125,
    year: 2024,
  } as const;

  it("says type, first genre, a film's runtime and year", () => {
    expect(heroMeta({ ...details, tags: [...details.tags] })).toBe("Movie · Drama · 2h 5m · 2024");
  });

  it("leaves out a series' runtime, a genre that repeats the type, and what is missing", () => {
    expect(
      heroMeta({ type: "TvSeries", kind: "series", tags: ["series"], duration: 45, year: null }),
    ).toBe("Series");
  });
});

describe("hero paging", () => {
  it("wraps round both ends", () => {
    expect(stepPage(["a", "b", "c"], "c", 1)).toBe("a");
    expect(stepPage(["a", "b", "c"], "a", -1)).toBe("c");
    expect(stepPage(["a"], "a", 1)).toBe("a");
  });

  it("turns with a sideways swipe and the arrow keys, mirrored right to left", () => {
    expect(swipeStep(-60, 10, false)).toBe(1);
    expect(swipeStep(60, 10, false)).toBe(-1);
    expect(swipeStep(60, 10, true)).toBe(1);
    expect(swipeStep(-60, 10, true)).toBe(-1);
    expect(swipeStep(30, 0, false)).toBe(0);
    expect(swipeStep(60, 90, false)).toBe(0);
    expect(keyStep("ArrowRight", false)).toBe(1);
    expect(keyStep("ArrowRight", true)).toBe(-1);
    expect(keyStep("Enter", false)).toBe(0);
  });
});

const pictures = (background: string | null, poster: string | null = null) => ({
  background,
  poster,
});

describe("a title's picture", () => {
  it("is the backdrop, then the poster", () => {
    expect(heroPicture(pictures("b", "p"))).toBe("b");
    expect(heroPicture(pictures(null, "p"))).toBe("p");
    expect(heroPicture(pictures("b", "p"), ["b"])).toBe("p");
  });

  it("is missing without either, or when both failed", () => {
    expect(heroPicture(pictures(null))).toBeUndefined();
    expect(heroPicture(pictures(" ", ""))).toBeUndefined();
    expect(heroPicture(pictures("b", "p"), ["b", "p"])).toBeUndefined();
  });
});

describe("a poster as the backdrop", () => {
  const shape = (naturalWidth: number, naturalHeight: number) => ({ naturalWidth, naturalHeight });

  it("needs to be a landscape one", () => {
    expect(isLandscape(shape(1280, 720))).toBe(true);
    expect(isLandscape(shape(640, 480))).toBe(true);
    expect(isLandscape(shape(500, 500))).toBe(false);
    expect(isLandscape(shape(500, 750))).toBe(false);
  });

  it("needs a size, which a picture that hasn't loaded lacks", () => {
    expect(isLandscape(shape(0, 0))).toBe(false);
  });
});

describe("sources without pictures", () => {
  it("counts a source as bare only when every title loaded and none had one", () => {
    const none = pictures(null);
    expect(hasPictures([none, none])).toBe(false);
    expect(hasPictures([undefined, pictures("b")])).toBe(true);
    expect(hasPictures([none, pictures(null, "p")])).toBe(true);
    expect(hasPictures([none, null])).toBeUndefined();
    expect(hasPictures([none, undefined])).toBeUndefined();
    expect(hasPictures([])).toBeUndefined();
  });

  it("remembers a few names and forgets one that turns out to have pictures", () => {
    expect(notePictures(["a"], "b", false)).toEqual(["a", "b"]);
    expect(notePictures(["a", "b"], "a", true)).toEqual(["b"]);
    const many = Array.from({ length: 20 }, (_, i) => `${i}`);
    expect(notePictures(many, "new", false)).toEqual([...many.slice(1), "new"]);
  });
});
