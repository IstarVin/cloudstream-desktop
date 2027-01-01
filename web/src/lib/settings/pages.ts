import {
  AppWindow,
  Captions,
  CirclePlay,
  Download,
  Globe,
  HardDrive,
  ListOrdered,
  MonitorPlay,
  MonitorSmartphone,
  Puzzle,
  RefreshCw,
  SkipForward,
} from "@lucide/svelte";

/** Where a page's settings live: in this browser, on the server for everyone, or with your sign-in. */
export type SettingsScope = "browser" | "server" | "account";

export const SETTINGS_PAGES = [
  { id: "general", title: "General", scope: "browser", icon: AppWindow },
  { id: "player", title: "Player", scope: "browser", icon: CirclePlay },
  { id: "subtitles", title: "Subtitles", scope: "browser", icon: Captions },
  { id: "plugins", title: "Plugins", scope: "server", icon: Puzzle },
  { id: "local", title: "Local files", scope: "server", icon: HardDrive },
  { id: "autoplay", title: "Auto-play and skipping", scope: "server", icon: SkipForward },
  { id: "priority", title: "Source priority", scope: "server", icon: ListOrdered },
  { id: "downloads", title: "Downloads", scope: "server", icon: Download },
  { id: "desktop-player", title: "Desktop player", scope: "server", icon: MonitorPlay },
  { id: "browser", title: "Server browser", scope: "server", icon: Globe },
  { id: "sync", title: "Sync", scope: "server", icon: RefreshCw },
  { id: "devices", title: "Devices and sign-in", scope: "account", icon: MonitorSmartphone },
] as const satisfies {
  id: string;
  title: string;
  scope: SettingsScope;
  icon: typeof Globe;
}[];

export type SettingsPageId = (typeof SETTINGS_PAGES)[number]["id"];

export const settingsHref = (id: SettingsPageId) => `/settings/${id}`;

/** Settings used to be tabs behind a `#settings-…` fragment; bookmarks to those still work. */
const OLD_TABS: Record<string, SettingsPageId> = {
  playback: "autoplay",
  priority: "priority",
  content: "general",
  downloads: "downloads",
  browser: "browser",
  plugins: "plugins",
  devices: "devices",
};

export function pageForOldTab(hash: string): SettingsPageId | undefined {
  const id = /^#settings-(.+)$/.exec(hash)?.[1];
  return id ? OLD_TABS[id] : undefined;
}
