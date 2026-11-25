import { describe, expect, it } from "vite-plus/test";
import {
  filterPlugins,
  groupPlugins,
  hasUpdate,
  hostOf,
  linkWarning,
  needsAttention,
} from "./plugins";
import type { PluginInfo, PluginSource } from "./types";

const plugin = (over: Partial<PluginInfo>): PluginInfo => ({
  id: "P",
  name: "P",
  version: 1,
  description: null,
  status: "loaded",
  error: null,
  nsfw: false,
  tvTypes: [],
  enabled: true,
  providers: [],
  lastUsed: 0,
  settingsFiles: [],
  linkage: [],
  ...over,
});

const source = (over: Partial<PluginSource>): PluginSource => ({
  mode: "repo",
  devPath: "",
  devAvailable: false,
  repoUrls: [],
  checkedAt: 0,
  updates: [],
  ...over,
});

describe("plugin status", () => {
  it("prefers the runtime linkage error and counts load-time ones", () => {
    expect(linkWarning(plugin({}))).toBeNull();
    expect(linkWarning(plugin({ linkage: ["a.B.c()"] }))).toBe(
      "1 call into the runtime won't link, e.g. a.B.c()",
    );
    expect(linkWarning(plugin({ linkage: ["x", "y"] }))).toMatch(/^2 calls/);
    expect(linkWarning(plugin({ linkage: ["x"], runtimeLinkage: "boom" }))).toBe("boom");
  });

  it("offers an update only for a newer version of an installed plugin", () => {
    expect(hasUpdate(plugin({ available: 2 }))).toBe(true);
    expect(hasUpdate(plugin({ available: 1 }))).toBe(false);
    expect(hasUpdate(plugin({ available: 2, version: null }))).toBe(false);
    expect(hasUpdate(plugin({ available: 2, status: "missing" }))).toBe(false);
  });

  it("flags failed, missing and partly linking plugins", () => {
    expect(needsAttention(plugin({}))).toBe(false);
    expect(needsAttention(plugin({ status: "error" }))).toBe(true);
    expect(needsAttention(plugin({ status: "missing" }))).toBe(true);
    expect(needsAttention(plugin({ linkage: ["x"] }))).toBe(true);
    expect(needsAttention(plugin({ status: "disabled", linkage: ["x"] }))).toBe(false);
  });

  it("names a repo by its host, or the raw text when it isn't a URL", () => {
    expect(hostOf("https://example.com/repo.json")).toBe("example.com");
    expect(hostOf("shortcode")).toBe("shortcode");
  });
});

describe("filterPlugins", () => {
  const list = [
    plugin({ id: "a", name: "Alpha", providers: ["AlphaTV"] }),
    plugin({
      id: "b",
      name: "Beta",
      description: "Korean dramas",
      enabled: false,
      status: "disabled",
    }),
    plugin({ id: "c", name: "Gamma", status: "error" }),
  ];
  const none = () => false;
  const ids = (ps: PluginInfo[]) => ps.map((p) => p.id);

  it("matches name, description and providers, ignoring case and spaces", () => {
    expect(ids(filterPlugins(list, "  alphatv ", "all", none))).toEqual(["a"]);
    expect(ids(filterPlugins(list, "KOREAN", "all", none))).toEqual(["b"]);
    expect(ids(filterPlugins(list, "", "all", none))).toEqual(["a", "b", "c"]);
  });

  it("filters by state but keeps plugins mid-change visible", () => {
    expect(ids(filterPlugins(list, "", "enabled", none))).toEqual(["a", "c"]);
    expect(ids(filterPlugins(list, "", "disabled", none))).toEqual(["b"]);
    expect(ids(filterPlugins(list, "", "attention", none))).toEqual(["c"]);
    expect(ids(filterPlugins(list, "", "disabled", (id) => id === "a"))).toEqual(["a", "b"]);
  });
});

describe("groupPlugins", () => {
  const a = plugin({ id: "a", repo: "https://one.test/repo.json" });
  const b = plugin({ id: "b", repo: "https://two.test/repo.json" });
  const orphan = plugin({ id: "c", repo: "https://gone.test/repo.json" });

  it("returns one unlabelled group in dev mode", () => {
    expect(groupPlugins([a, b], source({ mode: "dev" }))).toEqual([
      { key: "all", label: "", plugins: [a, b] },
    ]);
  });

  it("groups by repo in priority order, drops empty repos and collects the rest under Other", () => {
    const src = source({
      repos: [
        { url: "https://two.test/repo.json", name: "Two" },
        { url: "https://empty.test/repo.json" },
        { url: "https://one.test/repo.json" },
      ],
    });
    expect(groupPlugins([a, b, orphan], src)).toEqual([
      { key: "https://two.test/repo.json", label: "Two", plugins: [b] },
      { key: "https://one.test/repo.json", label: "one.test", plugins: [a] },
      { key: "other", label: "Other", plugins: [orphan] },
    ]);
  });

  it("falls back to repoUrls before the repos are read", () => {
    const src = source({ repoUrls: ["https://one.test/repo.json"] });
    expect(groupPlugins([a], src)).toEqual([
      { key: "https://one.test/repo.json", label: "one.test", plugins: [a] },
    ]);
  });
});
