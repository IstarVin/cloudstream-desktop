import type { PlayerPrefs } from "../player/prefs.svelte";
import type { AuthSession } from "../api";
import type {
  BrowserMode,
  BrowserStatus,
  DownloadTools,
  LocalLibrary,
  PluginInfo,
  PluginSource,
  Settings,
  Status,
  SyncCounts,
  SyncStatus,
} from "../types";

/** What a page is set to right now, shown under its name in the settings list. */
export interface Summary {
  text: string;
  /** `accent` asks for something, `danger` means it can't work as it is. */
  tone?: "warning" | "danger";
}

const join = (...parts: (string | false | 0 | null | undefined)[]) =>
  parts.filter(Boolean).join(" · ");
const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

export const generalSummary = (deviceName: string, castHere: boolean): Summary => ({
  text: join(deviceName, !castHere && "Casting off"),
});

export const playerSummary = (p: Pick<PlayerPrefs, "seekStep" | "holdSpeed">): Summary => ({
  text: `Seek ${p.seekStep} s · Hold for ${p.holdSpeed}×`,
});

export const subtitleSummary = (
  p: Pick<PlayerPrefs, "subtitleScale" | "subtitleBackground">,
): Summary => ({
  text: `${Math.round(p.subtitleScale * 100)}% · ${p.subtitleBackground ? "Dark box" : "Outline"}`,
});

export function pluginsSummary(
  plugins: PluginInfo[] | undefined,
  src: PluginSource | undefined,
): Summary | null {
  if (!plugins || !src) return null;
  if (src.mode === "repo" && !src.repoUrls.length)
    return { text: "Add a repository to get started", tone: "warning" };
  if (!plugins.length) return { text: "No plugins found" };
  const on = plugins.filter((p) => p.enabled).length;
  if (!on) return { text: `None of ${plugins.length} turned on`, tone: "warning" };
  const failed = plugins.filter((p) => p.status === "error").length;
  return {
    text: join(
      `${on} of ${plugins.length} on`,
      src.updates.length > 0 && count(src.updates.length, "update"),
      failed > 0 && `${failed} failed`,
    ),
  };
}

export function localSummary(l: LocalLibrary | undefined): Summary | null {
  if (!l) return null;
  if (!l.folders.length) return { text: "No folders yet" };
  const away = l.folders.filter((f) => f.error).length;
  if (away) return { text: `${count(away, "folder")} can't be read`, tone: "warning" };
  return {
    text: join(
      count(l.folders.length, "folder"),
      l.scanning ? "Reading" : l.tmdb.unsure > 0 && `${l.tmdb.unsure} to check`,
    ),
  };
}

export const autoplaySummary = (
  s: Pick<Settings, "autoplay_best" | "autoplay_next" | "skip_segments">,
): Summary => ({
  text: join(
    s.autoplay_best && s.autoplay_next
      ? "Auto-play on"
      : s.autoplay_best
        ? "Plays the best link"
        : s.autoplay_next
          ? "Plays the next episode"
          : "Auto-play off",
    { prompt: "Offers to skip intros", auto: "Skips intros", off: "" }[s.skip_segments],
  ),
});

export function prioritySummary(
  s: Pick<Settings, "source_profile" | "source_profiles">,
  unsaved: boolean,
): Summary {
  if (unsaved) return { text: "Unsaved changes", tone: "warning" };
  return { text: s.source_profiles.find((p) => p.id === s.source_profile)?.name ?? "No profile" };
}

/** The tools downloads need that the server doesn't have. */
export const missingTools = (tools: DownloadTools): string[] =>
  [!tools.ytDlp && "yt-dlp", !tools.aria2c && "aria2c"].filter((t) => typeof t === "string");

export function downloadsSummary(
  s: Pick<Settings, "download_concurrent" | "download_subtitles">,
  tools: DownloadTools | undefined,
): Summary {
  if (tools && !tools.enabled) return { text: "Turned off on the server" };
  const missing = tools ? missingTools(tools) : [];
  if (missing.length) return { text: `Needs ${missing.join(" and ")}`, tone: "danger" };
  return {
    text: join(`${s.download_concurrent} at once`, s.download_subtitles && "With subtitles"),
  };
}

export function desktopPlayerSummary(
  s: Pick<Settings, "proxy_all">,
  status: Pick<Status, "mpvAvailable"> | undefined,
): Summary {
  if (status && !status.mpvAvailable) return { text: "Not available on this server" };
  return { text: s.proxy_all ? "Streams go through the proxy" : "Plays streams directly" };
}

export const BROWSER_MODES: { id: BrowserMode; name: string; description: string }[] = [
  { id: "headless", name: "Headless", description: "No window" },
  { id: "xvfb", name: "Virtual display", description: "Passes more checks" },
  { id: "headed", name: "Visible window", description: "Solve checks yourself" },
];

export function browserSummary(b: BrowserStatus | undefined): Summary | null {
  if (!b) return null;
  if (!b.executable) return { text: "Chromium isn't installed", tone: "danger" };
  return {
    text: join(
      BROWSER_MODES.find((m) => m.id === b.configuredMode)?.name,
      b.running && "Running",
      b.clearances.length > 0 && count(b.clearances.length, "saved check"),
    ),
  };
}

export const devicesSummary = (sessions: AuthSession[] | undefined): Summary | null =>
  sessions ? { text: `${count(sessions.length, "device")} signed in` } : null;

export function syncSummary(s: SyncStatus | undefined): Summary | null {
  if (!s) return null;
  if (s.state === "off") return { text: "Not connected" };
  if (s.error) return { text: "Couldn't reach the hub", tone: "warning" };
  if (s.state === "choose")
    return s.hub ? { text: "Choose how to join", tone: "warning" } : { text: "Connecting…" };
  return { text: s.pending > 0 ? `${count(s.pending, "change")} to send` : "In step" };
}

/** What a hub or a server has, in words: "12 titles in the history, 3 in the library". */
export function syncCounts(c: SyncCounts): string {
  const parts = [
    c.history && `${count(c.history, "title")} in the history`,
    c.watched && count(c.watched, "watched episode"),
    c.bookmark && `${c.bookmark} in the library`,
    c.repo && count(c.repo, "plugin repo"),
    c.plugin && `${count(c.plugin, "plugin")} turned on`,
    c["plugin-setting"] && count(c["plugin-setting"], "plugin setting"),
    c.profiles && "source profiles",
    c.setting && "playback settings",
  ].filter((part) => typeof part === "string");
  return parts.join(", ") || "nothing yet";
}
