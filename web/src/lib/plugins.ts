import type { PluginInfo, PluginSource } from "./types";

export type PluginFilter = "all" | "enabled" | "disabled" | "attention";

/**
 * Runs a repo-mode plugin action under [key] ("check", "all" or a plugin id), so its button can show a spinner.
 * Batch actions report per-plugin failures alongside the updated source.
 */
export type RepoAction = (
  key: string,
  fn: () => Promise<PluginSource | { failed: Record<string, string>; source: PluginSource }>,
) => Promise<void>;

/** One repository with what the server has from it (repo mode). */
export interface Repository {
  url: string;
  name: string;
  iconUrl?: string | null;
  /** Why its index couldn't be read on the last check. */
  error?: string | null;
  plugins: PluginInfo[];
}

/** A loaded plugin that won't fully link against this runtime. */
export const linkWarning = (p: PluginInfo): string | null =>
  p.runtimeLinkage ??
  (p.linkage.length
    ? `${p.linkage.length} call${p.linkage.length > 1 ? "s" : ""} into the runtime won't link, e.g. ${p.linkage[0]}`
    : null);

export const hasUpdate = (p: PluginInfo): boolean =>
  p.available != null && p.version != null && p.available > p.version && p.status !== "missing";

export const needsAttention = (p: PluginInfo): boolean =>
  p.status === "error" || p.status === "missing" || (p.status === "loaded" && !!linkWarning(p));

export function hostOf(url: string): string {
  try {
    return new URL(url).host;
  } catch {
    return url;
  }
}

/**
 * The plugins whose name, description or providers contain [query] and that pass [filter]. A plugin that is being
 * enabled or disabled stays visible whatever the filter, so it doesn't vanish mid-change.
 */
export function filterPlugins(
  plugins: PluginInfo[],
  query: string,
  filter: PluginFilter,
  changing: (id: string) => boolean,
): PluginInfo[] {
  const q = query.trim().toLocaleLowerCase();
  return plugins.filter((p) => {
    const matchesSearch =
      !q ||
      [p.name, p.description ?? "", ...p.providers].some((value) =>
        value.toLocaleLowerCase().includes(q),
      );
    return (
      matchesSearch &&
      (changing(p.id) ||
        filter === "all" ||
        (filter === "enabled" && p.enabled) ||
        (filter === "disabled" && !p.enabled) ||
        (filter === "attention" && needsAttention(p)))
    );
  });
}

/** The key of the group holding plugins whose repository isn't in the list any more. */
export const OTHER_REPOSITORY = "other";

/** Every repository of [urls] in priority order with its plugins, then the plugins that belong to none of them. */
export function repositories(
  urls: string[],
  plugins: PluginInfo[],
  src: PluginSource | undefined,
): Repository[] {
  const list: Repository[] = urls.map((url) => {
    const info = src?.repos?.find((r) => r.url === url);
    return {
      url,
      name: info?.name || hostOf(url),
      iconUrl: info?.iconUrl,
      error: info?.error,
      plugins: plugins.filter((p) => p.repo === url),
    };
  });
  const other = plugins.filter((p) => !p.repo || !urls.includes(p.repo));
  if (other.length) list.push({ url: OTHER_REPOSITORY, name: "Other plugins", plugins: other });
  return list;
}

/** "9 of 14 plugins on", for a repository's row and page. */
export function pluginCount(plugins: PluginInfo[]): string {
  if (!plugins.length) return "No plugins";
  const on = plugins.filter((p) => p.enabled).length;
  const noun = plugins.length === 1 ? "plugin" : "plugins";
  return on === plugins.length
    ? `${on === 1 ? "1" : `All ${on}`} ${noun} on`
    : `${on} of ${plugins.length} ${noun} on`;
}

/** A plugin's providers, unless it only has one that repeats its own name. */
export const otherProviders = (p: PluginInfo): string[] =>
  p.providers.length === 1 && p.providers[0].toLowerCase() === p.name.toLowerCase()
    ? []
    : p.providers;

/** Whether switching a plugin [on] or off has worked; `null` while the server is still loading or unloading it. */
export function switchOutcome(
  p: PluginInfo | undefined,
  on: boolean,
  building: boolean,
): boolean | null {
  if (!p) return false;
  if (p.enabled !== on) return null;
  if (!on) return p.status === "disabled" ? true : null;
  if (p.status === "loaded") return true;
  return p.status === "error" || (p.status === "missing" && !building) ? false : null;
}
