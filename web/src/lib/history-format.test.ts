import { describe, expect, it } from "vite-plus/test";
import { shortTimeLeft, timeLeft, watchedAgo, wideImages } from "./history-format";

describe("timeLeft", () => {
  it("counts in minutes, then hours", () => {
    expect(timeLeft(60, 1800)).toBe("29 min left");
    expect(timeLeft(0, 3900)).toBe("1 h 5 min left");
    expect(timeLeft(undefined, 7200)).toBe("2 h left");
    expect(timeLeft(590, 600)).toBe("Under 1 min left");
  });

  it("says nothing without a length", () => {
    expect(timeLeft(30, 0)).toBeNull();
    expect(timeLeft(30, undefined)).toBeNull();
  });
});

describe("shortTimeLeft", () => {
  it("fits a card's corner", () => {
    expect(shortTimeLeft(60, 1200)).toBe("19m left");
    expect(shortTimeLeft(0, 3900)).toBe("1h 5m left");
    expect(shortTimeLeft(undefined, 7200)).toBe("2h left");
    expect(shortTimeLeft(590, 600)).toBe("1m left");
    expect(shortTimeLeft(30, 0)).toBeNull();
    expect(shortTimeLeft(30, undefined)).toBeNull();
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
    expect(watchedAgo(now - 2 * 60_000, now)).toBe("2 min ago");
    expect(watchedAgo(now - 3 * 60 * 60_000, now)).toBe("3 h ago");
    expect(watchedAgo(0, now)).toBe(new Date(0).toLocaleDateString());
  });
});
