import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { addSearch, MAX_RECENT, recentSearches } from "./recent-searches.svelte";

describe("recent searches", () => {
  const saved = new Map<string, string>();
  beforeEach(() => {
    vi.stubGlobal("localStorage", {
      getItem: (k: string) => saved.get(k) ?? null,
      setItem: (k: string, v: string) => saved.set(k, v),
    });
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    saved.clear();
  });

  it("keeps the newest first, without repeats, and caps the list", () => {
    let list: string[] = [];
    for (const q of ["dune", "bear", "Dune ", "arcane"]) list = addSearch(list, q);
    expect(list).toEqual(["arcane", "Dune", "bear"]);
    for (let i = 1; i <= 10; i++) list = addSearch(list, `q${i}`);
    expect(list).toHaveLength(MAX_RECENT);
    expect(list[0]).toBe("q10");
    expect(addSearch([], "   ")).toEqual([]);
  });

  it("saves, removes one and clears", () => {
    for (const q of ["dune", "bear", "arcane"]) recentSearches.add(q);
    recentSearches.remove("bear");
    recentSearches.reload();
    expect(recentSearches.items).toEqual(["arcane", "dune"]);
    recentSearches.clear();
    recentSearches.reload();
    expect(recentSearches.items).toEqual([]);
  });

  it("starts empty when what is stored is not a list", () => {
    saved.set("recent-searches", "{oops");
    recentSearches.reload();
    expect(recentSearches.items).toEqual([]);
  });
});
