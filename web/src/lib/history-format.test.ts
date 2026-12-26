import { describe, expect, it } from "vite-plus/test";
import { episodeLine, timeLeft, watchedAgo, wideImages } from "./history-format";

describe("timeLeft", () => {
  it("counts in minutes, then hours, and says nothing without a length", () => {
    expect(timeLeft(60, 1200)).toBe("19m left");
    expect(timeLeft(0, 3900)).toBe("1h 5m left");
    expect(timeLeft(undefined, 7200)).toBe("2h left");
    expect(timeLeft(590, 600)).toBe("1m left");
    expect(timeLeft(30, 0)).toBeNull();
    expect(timeLeft(30, undefined)).toBeNull();
  });
});

describe("episodeLine", () => {
  it("reads the same however the label was saved", () => {
    const line = { number: "S1 E1", name: "The Boy Who Lived" };
    expect(episodeLine("S1E1: The Boy Who Lived")).toEqual(line);
    expect(episodeLine("S1E1 · The Boy Who Lived")).toEqual(line);
  });

  it("leaves out a name that only repeats the number", () => {
    expect(episodeLine("S1E1 · Episode 1")).toEqual({ number: "S1 E1", name: null });
    expect(episodeLine("E7: Episode 07")).toEqual({ number: "E7", name: null });
    expect(episodeLine("S1E11: Episode 1")).toEqual({ number: "S1 E11", name: "Episode 1" });
    expect(episodeLine("Episode 5")).toEqual({ number: null, name: "Episode 5" });
    expect(episodeLine(null)).toEqual({ number: null, name: null });
  });
});

describe("wideImages", () => {
  it("prefers the episode's picture, then the title's, then the poster", () => {
    expect(wideImages({ poster: "p", background: "b", episodeImage: "e" })).toEqual([
      "e",
      "b",
      "p",
    ]);
    expect(wideImages({ poster: "p", background: "b", episodeImage: null })).toEqual(["b", "p"]);
    expect(wideImages({ poster: "p" })).toEqual(["p"]);
    expect(wideImages({ poster: null })).toEqual([]);
  });
});

describe("watchedAgo", () => {
  const now = 10 * 24 * 60 * 60_000;

  it("is relative for a day, then a date", () => {
    expect(watchedAgo(now - 10_000, now)).toBe("Just now");
    expect(watchedAgo(now - 2 * 60_000, now)).toBe("2m ago");
    expect(watchedAgo(now - 3 * 60 * 60_000, now)).toBe("3h ago");
    expect(watchedAgo(0, now)).toBe(new Date(0).toLocaleDateString());
  });
});
