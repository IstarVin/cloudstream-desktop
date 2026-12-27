/** Recent searches, kept in this browser like the Android app's: newest first, no repeats (ignoring case), capped. */
const KEY = "recent-searches";
export const MAX_RECENT = 8;

export function addSearch(list: string[], query: string): string[] {
  const q = query.trim();
  if (!q) return list;
  return [q, ...list.filter((s) => s.toLowerCase() !== q.toLowerCase())].slice(0, MAX_RECENT);
}

/** Storage can be missing, blocked or hold something else; the list is then empty. */
function load(): string[] {
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(KEY) ?? "[]");
    return Array.isArray(saved) ? saved.filter((s) => typeof s === "string") : [];
  } catch {
    return [];
  }
}

class RecentSearches {
  items = $state(load());

  /** Picks up what another tab has saved. */
  reload() {
    this.items = load();
  }

  add(query: string) {
    this.save(addSearch(load(), query));
  }

  remove(query: string) {
    this.save(load().filter((s) => s !== query));
  }

  clear() {
    this.save([]);
  }

  private save(list: string[]) {
    this.items = list;
    try {
      localStorage.setItem(KEY, JSON.stringify(list));
    } catch {
      // Not saved; the list still holds until the page reloads.
    }
  }
}

export const recentSearches = new RecentSearches();
