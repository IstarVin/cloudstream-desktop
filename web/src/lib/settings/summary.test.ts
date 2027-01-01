import { describe, expect, it } from "vite-plus/test";
import type {
  BrowserStatus,
  LocalLibrary,
  PluginInfo,
  PluginSource,
  Settings,
  SyncStatus,
} from "../types";
import {
  autoplaySummary,
  browserSummary,
  desktopPlayerSummary,
  devicesSummary,
  downloadsSummary,
  generalSummary,
  pluginsSummary,
  prioritySummary,
  subtitleSummary,
  syncCounts,
  syncSummary,
  localSummary,
} from "./summary";

const repo = (over: Partial<PluginSource> = {}): PluginSource => ({
  mode: "repo",
  devPath: "",
  devAvailable: false,
  repoUrls: ["https://example.org/repo.json"],
  checkedAt: 0,
  updates: [],
  ...over,
});
const plugins = (...states: [enabled: boolean, status: PluginInfo["status"]][]) =>
  states.map(([enabled, status], i) => ({ id: `P${i}`, enabled, status }) as PluginInfo);

const sync = (change: Partial<SyncStatus>): SyncStatus => ({
  state: "joined",
  url: "https://hub.example",
  fixed: false,
  lastSync: 1,
  pending: 0,
  local: {},
  backups: [],
  ...change,
});

describe("local files", () => {
  const library = (over: Partial<LocalLibrary> = {}): LocalLibrary => ({
    folders: [
      {
        id: 1,
        location: "/media/Films",
        name: "Films",
        kind: "auto",
        onHome: true,
        sort: "added",
        wide: false,
        titles: 3,
        scannedAt: 1,
      },
    ],
    scanning: false,
    browsable: true,
    version: 1,
    tmdb: { key: "own", left: 0, matched: 3, unsure: 0 },
    ...over,
  });

  it("says what the folders need", () => {
    expect(localSummary(undefined)).toBeNull();
    expect(localSummary(library({ folders: [] }))?.text).toBe("No folders yet");
    expect(localSummary(library())?.text).toBe("1 folder");
    expect(localSummary(library({ scanning: true }))?.text).toBe("1 folder · Reading");
    const unsure = { ...library().tmdb, unsure: 2 };
    expect(localSummary(library({ tmdb: unsure }))?.text).toBe("1 folder · 2 to check");
    const away = library().folders.map((f) => ({ ...f, error: "Away" }));
    expect(localSummary(library({ folders: away }))).toEqual({
      text: "1 folder can't be read",
      tone: "warning",
    });
  });
});

describe("sync", () => {
  it("says what sync needs or waits for", () => {
    expect(syncSummary(undefined)).toBeNull();
    expect(syncSummary(sync({ state: "off" }))?.text).toBe("Not connected");
    expect(syncSummary(sync({}))?.text).toBe("In step");
    expect(syncSummary(sync({ pending: 1 }))?.text).toBe("1 change to send");
    expect(syncSummary(sync({ state: "choose" }))?.text).toBe("Connecting…");
    expect(syncSummary(sync({ state: "choose", hub: {} }))).toEqual({
      text: "Choose how to join",
      tone: "warning",
    });
    expect(syncSummary(sync({ error: "No answer" }))?.tone).toBe("warning");
  });

  it("puts counts in words", () => {
    expect(syncCounts({})).toBe("nothing yet");
    expect(syncCounts({ history: 1, position: 9, watched: 4, bookmark: 0 })).toBe(
      "1 title in the history, 4 watched episodes",
    );
    expect(syncCounts({ bookmark: 3 })).toBe("3 in the library");
    expect(syncCounts({ repo: 1, plugin: 2, "plugin-setting": 1, profiles: 1, setting: 4 })).toBe(
      "1 plugin repo, 2 plugins turned on, 1 plugin setting, source profiles, playback settings",
    );
  });
});

describe("settings summaries", () => {
  it("names the device and says when casting is off", () => {
    expect(generalSummary("Firefox on Linux", true).text).toBe("Firefox on Linux");
    expect(generalSummary("Firefox on Linux", false).text).toBe("Firefox on Linux · Casting off");
  });

  it("describes subtitles", () => {
    expect(subtitleSummary({ subtitleScale: 1.15, subtitleBackground: true }).text).toBe(
      "115% · Dark box",
    );
  });

  it("counts plugins, updates and failures", () => {
    const list = plugins([true, "loaded"], [true, "error"], [false, "disabled"]);
    expect(pluginsSummary(list, repo({ updates: ["P0"] }))).toEqual({
      text: "2 of 3 on · 1 update · 1 failed",
    });
    expect(pluginsSummary(undefined, repo())).toBeNull();
  });

  it("points at what a new server needs next", () => {
    expect(pluginsSummary([], repo({ repoUrls: [] }))?.tone).toBe("warning");
    expect(pluginsSummary(plugins([false, "disabled"]), repo())).toEqual({
      text: "None of 1 turned on",
      tone: "warning",
    });
  });

  it("says which auto-play is on", () => {
    const s = { autoplay_best: true, autoplay_next: true, skip_segments: "prompt" } as Settings;
    expect(autoplaySummary(s).text).toBe("Auto-play on · Offers to skip intros");
    expect(autoplaySummary({ ...s, autoplay_next: false, skip_segments: "off" }).text).toBe(
      "Plays the best link",
    );
    expect(autoplaySummary({ ...s, autoplay_best: false, autoplay_next: false }).text).toBe(
      "Auto-play off · Offers to skip intros",
    );
  });

  it("shows the active profile, or that it has unsaved changes", () => {
    const s = { source_profile: 2, source_profiles: [{ id: 2, name: "Anime" }] } as Settings;
    expect(prioritySummary(s, false)).toEqual({ text: "Anime" });
    expect(prioritySummary(s, true).tone).toBe("warning");
  });

  it("warns when downloads can't run", () => {
    const s = { download_concurrent: 2, download_subtitles: true } as Settings;
    expect(downloadsSummary(s, undefined).text).toBe("2 at once · With subtitles");
    expect(downloadsSummary(s, { enabled: true, ytDlp: null, aria2c: null })).toEqual({
      text: "Needs yt-dlp and aria2c",
      tone: "danger",
    });
    expect(downloadsSummary(s, { enabled: false }).text).toBe("Turned off on the server");
  });

  it("covers a server without mpv or Chromium", () => {
    expect(desktopPlayerSummary({ proxy_all: false }, { mpvAvailable: false }).text).toBe(
      "Not available on this server",
    );
    const browser = { executable: null, configuredMode: "headless" } as BrowserStatus;
    expect(browserSummary(browser)?.tone).toBe("danger");
    expect(
      browserSummary({
        ...browser,
        executable: "/usr/bin/chromium",
        running: true,
        clearances: ["a.example", "b.example"],
      })?.text,
    ).toBe("Headless · Running · 2 saved checks");
  });

  it("counts signed-in devices", () => {
    expect(devicesSummary(undefined)).toBeNull();
    expect(devicesSummary([{ id: "1" }] as never)?.text).toBe("1 device signed in");
  });
});
