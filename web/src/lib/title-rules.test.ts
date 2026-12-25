import { describe, expect, it } from "vite-plus/test";
import { offersFind, offersJump, runtimeText, showsCards } from "./title-rules";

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
