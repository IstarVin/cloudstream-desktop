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

export interface PluginGroup {
  key: string;
  label: string;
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

/** Repo mode: the plugins under a heading per repo, in priority order, then "Other". Dev mode: one unlabelled list. */
export function groupPlugins(plugins: PluginInfo[], src: PluginSource | undefined): PluginGroup[] {
  if (src?.mode !== "repo") return [{ key: "all", label: "", plugins }];
  const repos = src.repos ?? src.repoUrls.map((url) => ({ url, name: null }));
  const groups = repos.map((r) => ({
    key: r.url,
    label: r.name || hostOf(r.url),
    plugins: plugins.filter((p) => p.repo === r.url),
  }));
  const known = new Set(repos.map((r) => r.url));
  const other = plugins.filter((p) => !p.repo || !known.has(p.repo));
  if (other.length) groups.push({ key: "other", label: "Other", plugins: other });
  return groups.filter((g) => g.plugins.length);
}
