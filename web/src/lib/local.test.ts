import { describe, expect, it } from "vite-plus/test";
import { findTitles, languageOptions, moved } from "./local";
import type { LocalTitle } from "./types";

const title = (id: number, name: string, file: string, found?: string): LocalTitle => ({
  id,
  name,
  file,
  show: false,
  match: found ? "auto" : "unsure",
  found: found ? { tmdbId: id, name: found } : null,
});

describe("local files", () => {
  it("finds titles by any of their names", () => {
    const titles = [
      title(1, "Sen to Chihiro", "a/sen.mkv", "Spirited Away"),
      title(2, "Amélie", "b/amelie.2001.mkv"),
    ];
    const ids = (query: string) => findTitles(titles, query).map((t) => t.id);
    expect(ids("")).toEqual([1, 2]);
    expect(ids(" spirited ")).toEqual([1]);
    expect(ids("sen to")).toEqual([1]);
    expect(ids("amelie")).toEqual([2]);
    expect(ids("2001")).toEqual([2]);
    expect(ids("heat")).toEqual([]);
  });

  it("moves a folder within the list only", () => {
    expect(moved([1, 2, 3], 2, -1)).toEqual([1, 3, 2]);
    expect(moved([1, 2, 3], 0, 1)).toEqual([2, 1, 3]);
    expect(moved([1, 2, 3], 0, -1)).toEqual([1, 2, 3]);
    expect(moved([1, 2, 3], 2, 1)).toEqual([1, 2, 3]);
  });

  it("offers the language that is set, also an unusual one", () => {
    expect(languageOptions("en-US").filter((o) => o.value === "en-US")).toHaveLength(1);
    expect(languageOptions("is-IS").map((o) => o.value)).toContain("is-IS");
  });
});
