import { describe, expect, it } from "vite-plus/test";
import {
  filterPlugins,
  hasUpdate,
  hostOf,
  linkWarning,
  needsAttention,
  otherProviders,
  pluginCount,
  repositories,
  switchOutcome,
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

describe("repositories", () => {
  const a = plugin({ id: "a", repo: "https://one.test/repo.json" });
  const b = plugin({ id: "b", repo: "https://two.test/repo.json" });
  const orphan = plugin({ id: "c", repo: "https://gone.test/repo.json" });

  it("lists every repository in priority order, even without plugins, and the rest at the end", () => {
    const urls = [
      "https://two.test/repo.json",
      "https://empty.test/repo.json",
      "https://one.test/repo.json",
    ];
    const src = source({
      repos: [
        { url: urls[0], name: "Two" },
        { url: urls[1], error: "Not found" },
      ],
    });
    expect(
      repositories(urls, [a, b, orphan], src).map((r) => [r.name, r.error, r.plugins]),
    ).toEqual([
      ["Two", undefined, [b]],
      ["empty.test", "Not found", []],
      ["one.test", undefined, [a]],
      ["Other plugins", undefined, [orphan]],
    ]);
  });

  it("works before the source is read", () => {
    expect(repositories(["https://one.test/repo.json"], [], undefined)).toMatchObject([
      { name: "one.test", plugins: [] },
    ]);
  });
});

describe("plugin rows", () => {
  it("counts the plugins that are on", () => {
    expect(pluginCount([])).toBe("No plugins");
    expect(pluginCount([plugin({})])).toBe("1 plugin on");
    expect(pluginCount([plugin({}), plugin({ enabled: false })])).toBe("1 of 2 plugins on");
    expect(pluginCount([plugin({}), plugin({})])).toBe("All 2 plugins on");
  });

  it("names providers only when they say more than the plugin", () => {
    expect(otherProviders(plugin({ name: "KissKH", providers: ["Kisskh"] }))).toEqual([]);
    expect(otherProviders(plugin({ name: "Pack", providers: ["One", "Two"] }))).toEqual([
      "One",
      "Two",
    ]);
  });
});

describe("switchOutcome", () => {
  it("waits until the plugin has loaded or unloaded", () => {
    expect(switchOutcome(plugin({ enabled: false, status: "disabled" }), true, false)).toBeNull();
    expect(switchOutcome(plugin({ status: "missing" }), true, true)).toBeNull();
    expect(switchOutcome(plugin({ enabled: false, status: "loaded" }), false, false)).toBeNull();
    expect(switchOutcome(plugin({}), true, false)).toBe(true);
    expect(switchOutcome(plugin({ enabled: false, status: "disabled" }), false, false)).toBe(true);
  });

  it("has failed when the plugin can't load or is gone", () => {
    expect(switchOutcome(plugin({ status: "error", error: "Bad jar" }), true, false)).toBe(false);
    expect(switchOutcome(plugin({ status: "missing" }), true, false)).toBe(false);
    expect(switchOutcome(undefined, true, false)).toBe(false);
  });
});
