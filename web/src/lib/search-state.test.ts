import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { searchState } from "./search-state.svelte";

class FakeEventSource {
  static last: FakeEventSource;
  private listeners = new Map<string, (e: { data?: string }) => void>();
  constructor() {
    FakeEventSource.last = this;
  }
  addEventListener(type: string, fn: (e: { data?: string }) => void) {
    this.listeners.set(type, fn);
  }
  emit(type: string, data?: object) {
    this.listeners.get(type)?.({ data: data && JSON.stringify(data) });
  }
  close() {}
}

const item = (url: string) => ({ provider: "Demo", url, name: url, type: "Movie", poster: null });

describe("searchState", () => {
  beforeEach(() => vi.stubGlobal("EventSource", FakeEventSource));
  afterEach(() => {
    searchState.reset();
    vi.unstubAllGlobals();
  });

  it("counts a provider with no matches as having answered, unlike a failed one", () => {
    searchState.run("dune", "");
    const es = FakeEventSource.last;
    es.emit("results", { provider: "Empty", items: [] });
    es.emit("error", { provider: "Broken", error: "timeout" });
    es.emit("done", {});
    expect(searchState.answered).toEqual(["Empty"]);
    expect(searchState.results).toEqual([]);
    expect(searchState.errors.map((e) => e.provider)).toEqual(["Broken"]);
    expect(searchState.searching).toBe(false);
  });

  it("says when the connection broke instead of blaming the providers", () => {
    searchState.run("dune", "");
    FakeEventSource.last.emit("error");
    expect([searchState.lost, searchState.searching, searchState.errors]).toEqual([
      true,
      false,
      [],
    ]);
    searchState.run("dune", "", true);
    expect([searchState.lost, searchState.searching]).toEqual([false, true]);
  });

  it("lists a repeated title once and starts over on the next search", () => {
    searchState.run("dune", "");
    FakeEventSource.last.emit("results", { provider: "Demo", items: [item("a"), item("a")] });
    expect(searchState.results[0].items).toHaveLength(1);
    searchState.expanded.push("Demo");
    searchState.run("dune two", "");
    expect([searchState.answered, searchState.expanded, searchState.results]).toEqual([[], [], []]);
  });
});
