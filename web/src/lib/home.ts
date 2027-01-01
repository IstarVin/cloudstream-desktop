import {
  hashKey,
  infiniteQueryOptions,
  isCancelledError,
  queryOptions,
  type QueryClient,
} from "@tanstack/svelte-query";
import { api } from "./api";
import { LOCAL_SOURCE } from "./local";
import type {
  Details,
  HomePage,
  HomeRow,
  PluginInfo,
  PluginSource,
  SearchItem,
  Status,
} from "./types";

export type HomeEmpty =
  | "loading"
  | "no-repos"
  | "no-plugins"
  | "none-enabled"
  | "failed"
  | "no-home";

/** Why Home has no source to show. Anything not fetched yet counts as still loading. */
export function homeEmptyState(
  status: Pick<Status, "building"> | undefined,
  plugins: Pick<PluginInfo, "enabled" | "status" | "error">[] | undefined,
  source: Pick<PluginSource, "mode" | "repoUrls"> | undefined,
): HomeEmpty {
  if (!status || !plugins || !source || status.building) return "loading";
  const enabled = plugins.filter((p) => p.enabled);
  // At startup an enabled plugin is "missing", with no reason yet, until it has been loaded.
  if (enabled.some((p) => p.status === "missing" && !p.error)) return "loading";
  if (source.mode === "repo" && !source.repoUrls.length) return "no-repos";
  if (!plugins.length) return "no-plugins";
  if (!enabled.length) return "none-enabled";
  return enabled.some((p) => p.status === "loaded") ? "no-home" : "failed";
}

/**
 * How long until Home asks for the server's status again: soon while sources are on their way, else only now and then,
 * to notice ones that came or went elsewhere.
 */
export function statusInterval(status: Pick<Status, "building"> | undefined, hasSources: boolean) {
  return status && !status.building && hasSources ? 30_000 : 4000;
}

export function mergeHomeRows(pages: HomePage[]): HomeRow[] {
  const rows = new Map<string, HomeRow>();
  const seen = new Map<string, Set<string>>();
  for (const page of pages) {
    for (const row of page.rows) {
      if (!rows.has(row.name)) {
        rows.set(row.name, { ...row, items: [] });
        seen.set(row.name, new Set());
      }
      for (const item of row.items) {
        const key = JSON.stringify([item.provider, item.url]);
        if (seen.get(row.name)!.has(key)) continue;
        seen.get(row.name)!.add(key);
        rows.get(row.name)!.items.push(item);
      }
    }
  }
  return [...rows.values()];
}

export function nextHomePage(lastPage: HomePage, pages: HomePage[], lastPageParam: number) {
  if (!lastPage.hasNext) return undefined;
  // Stop providers that return empty or repeated pages, even if hasNext stays true.
  const previous = mergeHomeRows(pages.slice(0, -1));
  const hasNewItems = lastPage.rows.some((row) => {
    const seen = new Set(
      previous
        .find((r) => r.name === row.name)
        ?.items.map((i) => JSON.stringify([i.provider, i.url])),
    );
    return row.items.some((item) => !seen.has(JSON.stringify([item.provider, item.url])));
  });
  return hasNewItems ? lastPageParam + 1 : undefined;
}

/** How long a source's Home is good for. Files on the server cost nothing to ask for, and change while folders are read. */
export const homeStaleTime = (provider: string | undefined, minutes: number) =>
  provider === LOCAL_SOURCE ? 0 : minutes * 60_000;

export const homePagesOptions = (provider: string, section: number) =>
  infiniteQueryOptions({
    queryKey: ["home-pages", provider, section],
    queryFn: ({ pageParam }) => api.homeRow(provider, section, pageParam),
    initialPageParam: 1,
    getNextPageParam: nextHomePage,
    staleTime: homeStaleTime(provider, 5),
  });

/** A title's details, as the title page and Home's hero ask for them, so that one's answer serves the other. */
export const detailsOptions = (provider: string, url: string) =>
  queryOptions({
    queryKey: ["details", provider, url],
    queryFn: ({ signal }) => api.details(provider, url, signal),
  });

/**
 * Asks for each title's details, two at a time and in order. `settled` hears of each as it arrives, with null for one
 * that failed. Returns what stops it: nothing more is asked for or heard of, and the requests still running that nothing
 * else watches are cancelled, so that they don't hold up what comes next.
 */
export function loadDetails(
  client: QueryClient,
  titles: SearchItem[],
  settled: (title: SearchItem, details: Details | null) => void,
): () => void {
  let next = 0;
  let stopped = false;
  const running = new Set<string>();
  async function load() {
    while (!stopped && next < titles.length) {
      const title = titles[next++];
      const options = detailsOptions(title.provider, title.url);
      const hash = hashKey(options.queryKey);
      running.add(hash);
      let details: Details | null = null;
      for (;;) {
        try {
          details = await client.fetchQuery({ ...options, staleTime: 5 * 60_000, retry: false });
          break;
        } catch (error) {
          if (stopped) return;
          // Cancelled by someone else who was watching it, which is no failure: ask again.
          if (!isCancelledError(error)) break;
        }
      }
      running.delete(hash);
      if (!stopped) settled(title, details);
    }
  }
  void load();
  void load();
  return () => {
    stopped = true;
    // Once what takes this page's place is watching: a title page keeps the request it shares.
    setTimeout(() => {
      void client.cancelQueries({
        predicate: (query) => running.has(query.queryHash) && !query.getObserversCount(),
      });
    });
  };
}
