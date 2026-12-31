import { QueryClient, QueryObserver } from "@tanstack/svelte-query";
import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import {
  detailsOptions,
  homeEmptyState,
  loadDetails,
  mergeHomeRows,
  nextHomePage,
  statusInterval,
} from "./home";
import type { HomePage, SearchItem } from "./types";

const item = (url: string, provider = "Demo"): SearchItem => ({
  provider,
  url,
  name: url,
  type: "Movie",
  poster: null,
});
const page = (items: SearchItem[], hasNext = true): HomePage => ({
  rows: [{ name: "Featured", horizontal: false, items }],
  hasNext,
});

describe("asking for the server's status", () => {
  it("is quick until there is something to show, then rare", () => {
    expect(statusInterval(undefined, true)).toBe(4000);
    expect(statusInterval({ building: true }, true)).toBe(4000);
    expect(statusInterval({ building: false }, false)).toBe(4000);
    expect(statusInterval({ building: false }, true)).toBe(30_000);
  });
});

describe("home pagination", () => {
  it("merges matching rows in page order and removes overlapping titles", () => {
    const first = page([item("one"), item("two")]);
    const second = page([item("two"), item("three")]);
    expect(mergeHomeRows([first, second])[0].items.map((i) => i.url)).toEqual([
      "one",
      "two",
      "three",
    ]);
    expect(first.rows[0].items).toHaveLength(2);
  });

  it("keeps rows, poster orientation and provider identities separate", () => {
    const first = page([item("one"), item("one", "Other")]);
    first.rows.push({ name: "Trailers", horizontal: true, items: [item("one")] });
    const merged = mergeHomeRows([first]);
    expect(merged.map((r) => [r.name, r.horizontal, r.items.length])).toEqual([
      ["Featured", false, 2],
      ["Trailers", true, 1],
    ]);
  });

  it("advances using the last successful page number", () => {
    const first = page([item("one")]);
    const second = page([item("one"), item("two")]);
    expect(nextHomePage(first, [first], 1)).toBe(2);
    expect(nextHomePage(second, [first, second], 2)).toBe(3);
  });

  it("stops on final, empty or repeated pages even when hasNext is inaccurate", () => {
    const first = page([item("one")]);
    for (const last of [page([item("two")], false), page([]), page([item("one")])]) {
      expect(nextHomePage(last, [first, last], 2)).toBeUndefined();
    }
  });

  it("continues when another row still contributes new titles", () => {
    const first = page([item("one")]);
    const second = page([item("one")]);
    second.rows.push({ name: "Trailers", horizontal: true, items: [item("one")] });
    expect(nextHomePage(second, [first, second], 2)).toBe(3);
  });
});

describe("an empty home", () => {
  const idle = { building: false };
  const repos = { mode: "repo" as const, repoUrls: ["https://example.com/repo.json"] };
  const plugin = (
    enabled: boolean,
    status: "loaded" | "error" | "disabled" | "missing",
    error: string | null = null,
  ) => ({ enabled, status, error });

  it("is still loading until everything has answered and nothing is building", () => {
    expect(homeEmptyState(undefined, [], repos)).toBe("loading");
    expect(homeEmptyState(idle, undefined, repos)).toBe("loading");
    expect(homeEmptyState({ building: true }, [], repos)).toBe("loading");
    expect(homeEmptyState(idle, [plugin(true, "missing")], repos)).toBe("loading");
  });

  it("says what is missing first", () => {
    expect(homeEmptyState(idle, [], { mode: "repo", repoUrls: [] })).toBe("no-repos");
    expect(homeEmptyState(idle, [], repos)).toBe("no-plugins");
    expect(homeEmptyState(idle, [], { mode: "dev", repoUrls: [] })).toBe("no-plugins");
    expect(homeEmptyState(idle, [plugin(false, "disabled")], repos)).toBe("none-enabled");
  });

  it("tells plugins that failed from ones without a home page", () => {
    expect(homeEmptyState(idle, [plugin(true, "error", "boom")], repos)).toBe("failed");
    expect(homeEmptyState(idle, [plugin(true, "missing", "Not downloaded yet")], repos)).toBe(
      "failed",
    );
    expect(homeEmptyState(idle, [plugin(true, "loaded")], repos)).toBe("no-home");
  });
});

describe("loading the details of several titles", () => {
  let requests: { url: string; signal: AbortSignal; answer: () => void }[] = [];
  let client: QueryClient;
  const titles = [item("one"), item("two"), item("three")];
  const later = () => new Promise((resolve) => setTimeout(resolve, 5));

  beforeEach(() => {
    requests = [];
    client = new QueryClient();
    vi.stubGlobal(
      "fetch",
      (path: string, { signal }: { signal: AbortSignal }) =>
        new Promise<Response>((resolve, reject) => {
          const url = new URL(path, "http://x").searchParams.get("url")!;
          signal.addEventListener("abort", () => reject(new Error("aborted")));
          requests.push({ url, signal, answer: () => resolve(Response.json({ url })) });
        }),
    );
  });
  afterEach(() => vi.unstubAllGlobals());

  it("asks for two at a time, in order", async () => {
    const settled = vi.fn();
    loadDetails(client, titles, settled);
    await later();
    expect(requests.map((r) => r.url)).toEqual(["one", "two"]);
    requests[1].answer();
    await later();
    expect(requests.map((r) => r.url)).toEqual(["one", "two", "three"]);
    expect(settled.mock.calls).toEqual([[titles[1], { url: "two" }]]);
  });

  it("cancels what is running when stopped, and calls none of it failed", async () => {
    const settled = vi.fn();
    const stop = loadDetails(client, titles, settled);
    await later();
    stop();
    await later();
    expect(requests.map((r) => r.signal.aborted)).toEqual([true, true]);
    expect(settled).not.toHaveBeenCalled();
    const { queryKey } = detailsOptions("Demo", "one");
    expect(client.getQueryState(queryKey)?.status).toBe("pending");
  });

  it("leaves a request that another has started to watch", async () => {
    const stop = loadDetails(client, titles, vi.fn());
    await later();
    stop();
    // The page that takes over subscribes after the one that left is torn down.
    const off = new QueryObserver(client, detailsOptions("Demo", "two")).subscribe(() => {});
    await later();
    expect(requests.map((r) => [r.url, r.signal.aborted])).toEqual([
      ["one", true],
      ["two", false],
    ]);
    off();
  });

  it("asks again when another cancels a request", async () => {
    const settled = vi.fn();
    loadDetails(client, titles.slice(0, 1), settled);
    await later();
    await client.cancelQueries();
    await later();
    expect(requests.map((r) => r.url)).toEqual(["one", "one"]);
    requests[1].answer();
    await later();
    expect(settled.mock.calls).toEqual([[titles[0], { url: "one" }]]);
  });
});
