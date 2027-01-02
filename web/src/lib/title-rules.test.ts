import type { Episode } from "./types";
import { describe, expect, it } from "vite-plus/test";
import { offersFind, offersJump, runtimeText, seasonMark, showsCards } from "./title-rules";

const season = (length: number, pictures = 1) =>
  Array.from({ length }, (_, i) => ({ poster: i < pictures ? "picture.jpg" : null }));

describe("showsCards", () => {
  it("shows a short season with a picture as cards", () => {
    expect(showsCards(season(1))).toBe(true);
    expect(showsCards(season(20))).toBe(true);
  });

  it("keeps the list for a long season, and for one without pictures", () => {
    expect(showsCards(season(21, 21))).toBe(false);
    expect(showsCards(season(8, 0))).toBe(false);
    expect(showsCards([])).toBe(false);
  });
});

describe("find and jump", () => {
  it("offers Find from 21 episodes and Jump to next from 13", () => {
    expect([offersFind(20), offersFind(21)]).toEqual([false, true]);
    expect([offersJump(12), offersJump(13)]).toEqual([false, true]);
  });
});

describe("runtimeText", () => {
  it("words hours and minutes, leaving out what is nothing", () => {
    expect(runtimeText(125)).toBe("2h 5m");
    expect(runtimeText(45)).toBe("45m");
    expect(runtimeText(120)).toBe("2h");
    expect(runtimeText(60)).toBe("1h");
  });
});

it("marks what has aired and isn't watched, then takes the marks back", () => {
  const ep = (data: string, watched?: boolean, date?: number) =>
    ({
      data,
      date: date ?? null,
      progress: watched == null ? null : { watched, position: 0, duration: 0, updated: 0 },
    }) as unknown as Episode;
  const season = [ep("1", true), ep("2", false), ep("3"), ep("4", undefined, 200)];
  expect(seasonMark(season, 100)).toEqual({ watched: true, data: ["2", "3"] });
  expect(seasonMark([ep("1", true), ep("4", undefined, 200)], 100)).toEqual({
    watched: false,
    data: ["1"],
  });
  expect(seasonMark([ep("4", undefined, 200)], 100)).toBeNull();
});
