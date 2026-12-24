import { streamSearch } from "#lib/api";
import type { SearchItem } from "#lib/types";

/** Search results live outside the page so leaving Search and coming back keeps them (and the running search). */
class SearchState {
  results = $state<{ provider: string; items: SearchItem[] }[]>([]);
  errors = $state<{ provider: string; error: string }[]>([]);
  searching = $state(false);
  /** The connection to the server broke before the search was over. */
  lost = $state(false);
  /** Providers that replied, with or without matches. */
  answered = $state<string[]>([]);
  /** Providers whose whole list is shown rather than the first rows. */
  expanded = $state<string[]>([]);
  type = $state<string | null>(null);
  draft = $state("");
  private key: string | null = null;
  private stop: (() => void) | null = null;

  /** Starts a search unless this exact one is already running or finished; `force` reruns it. */
  run(q: string, provider: string, force = false): boolean {
    const key = `${provider}\n${q.trim()}`;
    if (!force && key === this.key) return false;
    this.stop?.();
    this.key = key;
    this.results = [];
    this.errors = [];
    this.answered = [];
    this.expanded = [];
    this.searching = false;
    this.lost = false;
    if (!q.trim()) return true;
    this.searching = true;
    this.stop = streamSearch(
      q.trim(),
      {
        results: (p, items) => {
          this.answered.push(p);
          // Some providers repeat a title; the list is keyed by URL.
          const unique = [...new Map(items.map((i) => [i.url, i])).values()];
          if (unique.length) this.results.push({ provider: p, items: unique });
        },
        error: (p, error) => this.errors.push({ provider: p, error }),
        lost: () => (this.lost = true),
        done: () => (this.searching = false),
      },
      provider || undefined,
    );
    return true;
  }

  /** Drops the results, so the next visit searches again (after a change to what's visible). */
  reset() {
    this.stop?.();
    this.stop = null;
    this.key = null;
    this.results = [];
    this.errors = [];
    this.answered = [];
    this.expanded = [];
    this.searching = false;
    this.lost = false;
  }
}

export const searchState = new SearchState();
