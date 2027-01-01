// Mirrors the server's DTOs (server/src/main/kotlin/desktop/api/Dto.kt and player/Playback.kt).

export interface Provider {
  name: string;
  plugin: string;
  mainUrl: string;
  lang: string;
  types: string[];
  nsfw: boolean;
  hasMainPage: boolean;
  iconUrl: string | null;
  /** When its plugin was first installed, kept across updates (repo mode); null in dev mode. */
  installedAt?: number | null;
}

/** POST /api/play-title: play a title's movie or next-up episode on a device (the server's mpv when device is null). */
export interface PlayTitleRequest {
  provider: string;
  url: string;
  device?: string | null;
}

export interface PluginInfo {
  /** Unique among the plugins: the name, qualified by its repo in repo mode. API paths take this. */
  id: string;
  name: string;
  /** Icon declared by plugins.json or the local module metadata. */
  iconUrl?: string | null;
  version: number | null;
  description: string | null;
  status: "loaded" | "error" | "disabled" | "missing";
  error: string | null;
  nsfw: boolean;
  tvTypes: string[];
  enabled: boolean;
  providers: string[];
  lastUsed: number;
  settingsFiles: string[];
  /** References into the runtime that won't link, found when the plugin loaded. */
  linkage: string[];
  /** The first linkage error a call into the plugin hit. */
  runtimeLinkage?: string | null;
  /** Repo mode: the version the repo offers, when it publishes a desktop jar. */
  available?: number | null;
  /** Repo mode: the version a rollback would restore. */
  previous?: number | null;
  /** Labelled settings the plugin declares; the form shows any other keys below them. */
  settingsSchema?: SettingField[];
  /** Repo mode: the URL of the repo it comes from. */
  repo?: string | null;
}

export interface RepoInfo {
  url: string;
  iconUrl?: string | null;
  /** The `name` from its repo.json, once read. */
  name?: string | null;
  /** Why its index couldn't be read on the last check. */
  error?: string | null;
}

export interface SettingField {
  file: string | null;
  key: string;
  type: "string" | "secret" | "boolean" | "int" | "choice";
  label: string;
  help?: string | null;
  default?: string | null;
  options: { value: string; label: string }[];
}

export type PluginSourceMode = "dev" | "repo";

export interface PluginSource {
  mode: PluginSourceMode;
  devPath: string;
  devAvailable: boolean;
  repoUrls: string[];
  repoName?: string | null;
  /** When the repo's index was last read, or 0. */
  checkedAt: number;
  error?: string | null;
  /** Ids of installed plugins with a newer version in their repo. */
  updates: string[];
  /** The repos in priority order, with their names; plugins are grouped by these. */
  repos?: RepoInfo[];
}

export interface SearchItem {
  provider: string;
  name: string;
  url: string;
  type: string | null;
  poster: string | null;
  posterHeaders?: Record<string, string>;
  quality?: string;
  year?: number;
  score?: number;
}

export interface HomeSection {
  index: number;
  name: string;
  horizontal: boolean;
}

export interface HomeRow {
  name: string;
  horizontal: boolean;
  items: SearchItem[];
}

export interface HomePage {
  rows: HomeRow[];
  hasNext: boolean;
}

export interface Progress {
  position: number;
  duration: number;
  watched: boolean;
  updated: number;
}

export interface Episode {
  data: string;
  name: string | null;
  season: number | null;
  episode: number | null;
  poster: string | null;
  description: string | null;
  date: number | null;
  runtime: number | null;
  dub?: string | null;
  progress?: Progress | null;
}

export interface Details {
  provider: string;
  url: string;
  name: string;
  type: string;
  kind: "movie" | "series" | "anime" | "live" | "torrent" | "other";
  poster: string | null;
  background: string | null;
  logo: string | null;
  plot: string | null;
  year: number | null;
  tags: string[];
  score: number | null;
  duration: number | null;
  contentRating: string | null;
  showStatus: string | null;
  actors: { name: string; image: string | null; role: string | null }[];
  trailers: string[];
  recommendations: SearchItem[];
  seasons: {
    season: number;
    name: string | null;
    displaySeason: number | null;
  }[];
  episodes: Episode[];
  movieData: string | null;
  movieProgress?: Progress | null;
  nsfw: boolean;
  bookmarked?: string | null;
  malId?: number | null;
  aniListId?: number | null;
  imdbId?: string | null;
  /** False for what is a file on the server already; left out by older servers. */
  downloadable?: boolean;
  /** Put together from the downloads so it could be played at once; loaded without `play` it has the rest. */
  partial?: boolean;
}

export interface Link {
  id: string;
  source: string;
  name: string;
  quality: number;
  qualityLabel: string;
  type: string;
  drm: boolean;
  playable: boolean;
  proxied: boolean;
  host: string;
  /** Arrival order within the episode's links. */
  order: number;
  /** The source's smoothed success ratio for this provider (0.5 when new). */
  score: number;
  successes: number;
  failures: number;
}

export interface Subtitle {
  id: string;
  lang: string;
  url: string;
  /** Guessed from the URL; `/api/subtitle` sniffs the real one. */
  format?: SubtitleFormat | null;
}

export type SubtitleFormat = "ass" | "vtt" | "srt" | "ttml";

/** A link made playable for a player in the browser: usually a same-origin `/proxy/...` path. */
export interface Stream {
  url: string;
  type: string;
  headers: Record<string, string>;
  proxied: boolean;
  clearKey?: { kid: string; key: string } | null;
}

export interface ProgressRequest {
  provider: string;
  url: string;
  data: string;
  watched?: boolean;
  position?: number;
  duration?: number;
  label?: string | null;
}

export interface Track {
  id: number;
  type: string;
  title: string | null;
  lang: string | null;
  selected: boolean;
  external: boolean;
}

export interface PlayerState {
  status: "idle" | "resolving" | "playing" | "paused" | "error";
  message?: string | null;
  position: number;
  duration: number;
  paused: boolean;
  volume: number;
  speed?: number;
  /** A held speed was locked on. */
  speedLocked?: boolean;
  title?: string | null;
  episodeLabel?: string | null;
  provider?: string | null;
  url?: string | null;
  data?: string | null;
  poster?: string | null;
  link?: Link | null;
  audioTracks: Track[];
  subTracks: Track[];
  hasNext: boolean;
  hasPrev: boolean;
  mpvRunning: boolean;
  /** The next episode's links, resolved in the background near the end. */
  next?: NextEpisode | null;
  /** Links of this item that failed to play this session. */
  failedLinks?: string[];
  /** The opening, ending or recap the position is in, while the player offers to skip it. */
  skip?: SkipRange | null;
}

/** What to play on a device; the server or the receiver picks a link unless linkId is set. */
export interface PlayRequest {
  provider: string;
  url: string;
  data: string;
  linkId?: string;
  subtitleIds?: string[];
  startAt?: number;
}

export interface PlayerCommand {
  seconds?: number;
  relative?: boolean;
  type?: string;
  id?: string;
  value?: number;
  linkId?: string;
}

export type DeviceKind = "web" | "phone" | "tv" | "mpv";

export interface DeviceInfo {
  id: string;
  name: string;
  kind: DeviceKind;
  /** Accepts casts. */
  receiver: boolean;
  /** The device that has picked this one as its player; only that device can pick it. */
  controller?: string | null;
}

/** A message on the /api/cast socket (server/.../api/Cast.kt). */
export type CastFrame =
  | {
      type: "hello";
      id: string;
      name: string;
      kind: DeviceKind;
      receiver: boolean;
    }
  | { type: "state"; state: PlayerState; device?: string | null }
  | { type: "claim"; device: string | null }
  | { type: "devices"; devices: DeviceInfo[] }
  | { type: "play"; request: PlayRequest; from?: string | null }
  | { type: "command"; cmd: string; body: PlayerCommand };

export interface SkipRange {
  type: "op" | "ed" | "recap";
  start: number;
  end: number;
}

export interface NextEpisode {
  label: string | null;
  status: "waiting" | "resolving" | "ready" | "failed";
  /** Playable links found so far. */
  links: number;
}

export interface HistoryEntry {
  provider: string;
  url: string;
  title: string;
  poster: string | null;
  type: string | null;
  lastWatched: number;
  episodeLabel?: string | null;
  position?: number;
  duration?: number;
  /** The title's wide picture; missing when its source has none or it was last played before these were kept. */
  background?: string | null;
  /** The picture of the episode in `episodeLabel`. */
  episodeImage?: string | null;
  /** What to hand the player for that episode, or the film; missing when nothing of it was saved. */
  episodeData?: string | null;
}

export interface ContinueEntry {
  provider: string;
  url: string;
  title: string;
  poster: string | null;
  episodeData: string;
  episodeLabel: string | null;
  position: number;
  duration: number;
  updated: number;
  background?: string | null;
  episodeImage?: string | null;
  /** The episode wasn't started: it follows the one watched last, which is finished. */
  upNext?: boolean;
}

export interface Bookmark {
  provider: string;
  url: string;
  title: string;
  poster: string | null;
  type: string | null;
  list: string;
  added: number;
}

export interface Settings {
  source_profile: number;
  source_profiles: SourceProfile[];
  mpv_extra_args: string[];
  autoplay_best: boolean;
  autoplay_next: boolean;
  disabled_plugins: string[];
  enabled_plugins: string[];
  /** NSFW visibility for a device that hasn't chosen its own (see `content` in nsfw.svelte.ts). */
  show_nsfw: boolean;
  proxy_all: boolean;
  skip_segments: SkipMode;
  chromium_mode: BrowserMode;
  plugin_source: PluginSourceMode;
  plugin_repo_urls: string[];
  /** Left out by servers from before sync. */
  sync_plugin_settings?: boolean;
  /** Install newer versions of installed plugins on their own (repo mode). */
  auto_update_plugins: boolean;
  /** The profile that ranks links for downloads (Cloudstream's "Download" profile). */
  download_source_profile: number;
  download_concurrent: number;
  download_connections: number;
  download_subtitles: boolean;
  /** A "Recently added" section for the source "Local". */
  local_recent: boolean;
  /** Look its titles up in TMDB. */
  local_tmdb: boolean;
  /** One's own API key for that, empty for the server's. */
  local_tmdb_key: string;
  /** Like `en-US`. */
  local_tmdb_language: string;
}

export type LocalKind = "auto" | "movies" | "shows" | "other";
export type LocalSort = "added" | "name" | "year";

/** A folder on the server whose videos the source "Local" shows. */
export interface LocalFolder {
  id: number;
  location: string;
  /** What its section on Home is called. */
  name: string;
  kind: LocalKind;
  onHome: boolean;
  sort: LocalSort;
  /** Landscape pictures instead of posters. */
  wide: boolean;
  titles: number;
  /** When it was last read; 0 for not yet. */
  scannedAt: number;
  /** Why it couldn't be read last time. */
  error?: string | null;
}

export type LocalFolderChange = Partial<
  Pick<LocalFolder, "name" | "kind" | "onHome" | "sort" | "wide">
>;

export interface LocalLibrary {
  folders: LocalFolder[];
  scanning: boolean;
  /** `browseLocal` can look for folders. */
  browsable: boolean;
  /** Another number whenever the source shows something else than before. */
  version: number;
  tmdb: {
    /** Whose API key is used. */
    key: "own" | "builtin" | "none";
    /** Why it couldn't be asked last time. */
    error?: string | null;
    /** Titles that are still to be looked up. */
    left: number;
    matched: number;
    /** Titles without an entry that somebody could pick one for. */
    unsure: number;
  };
}

/** The folders in one folder of the server; without a location the places to start from. */
export interface LocalPlace {
  location?: string | null;
  parent?: string | null;
  folders: { name: string; location: string }[];
}

/** An entry in TMDB that a title is or could be. */
export interface LocalMatch {
  tmdbId: number;
  name: string;
  year?: number | null;
  poster?: string | null;
  plot?: string | null;
}

/** A title by the name of its files, and what it was taken for. */
export interface LocalTitle {
  id: number;
  name: string;
  year?: number | null;
  show: boolean;
  /** One of its files, below the folder. */
  file: string;
  match: "new" | "auto" | "picked" | "unsure" | "none";
  found?: LocalMatch | null;
}

export interface SourceProfile {
  id: number;
  name: string;
  sourcePriorities: Record<string, number>;
  qualityPriorities: Record<string, number>;
  /** Added once per keyword found (case-insensitively) in a link's name or source. */
  keywordPriorities: Record<string, number>;
  hideFailedSources: boolean;
  hideNegativeSources: boolean;
  /** The total at which a link is auto-played without waiting for the others. Left out at its default (`autoPlayPriority`). */
  autoPlayPriority?: number;
}

export type SkipMode = "prompt" | "auto" | "off";

export type BrowserMode = "headless" | "xvfb" | "headed";

/** A browser check (Cloudflare or a page) the background browser couldn't pass. */
export interface BrowserCheck {
  id: string;
  kind: "cloudflare" | "page";
  host: string;
  url: string;
  since: number;
  solving: boolean;
}

export interface BrowserStatus {
  running: boolean;
  mode: BrowserMode | null;
  configuredMode: BrowserMode;
  executable: string | null;
  userAgent: string | null;
  error: string | null;
  checks: BrowserCheck[];
  clearances: string[];
}

export interface PrefEntry {
  key: string;
  type: string;
  value: string | null;
  default?: string | null;
}

export interface Status {
  building: boolean;
  plugins: number;
  loaded: number;
  providers: number;
  mpvRunning: boolean;
  /** Whether the server can play in mpv (off on a headless host such as Docker). */
  mpvAvailable: boolean;
  authed: boolean;
  loopback: boolean;
  /** What the server downloads with; missing on older servers. */
  downloads?: DownloadTools;
}

/** Counts of what servers share, by kind, see `SyncStatusDto`. */
export type SyncCounts = Partial<
  Record<
    | "history"
    | "position"
    | "watched"
    | "bookmark"
    | "repo"
    | "plugin"
    | "plugin-setting"
    | "profiles"
    | "setting",
    number
  >
>;

/** Sharing with other servers through a hub, see `SyncStatusDto`. */
export interface SyncStatus {
  /** `choose`: connected, but somebody has to say how to join. */
  state: "off" | "choose" | "joined";
  url: string;
  /** Set by the server's environment, so it can't be changed here. */
  fixed: boolean;
  /** 0 when no exchange worked since the server started. */
  lastSync: number;
  error?: string | null;
  pending: number;
  hub?: SyncCounts | null;
  local: SyncCounts;
  /** Why a server that was joined isn't any more. */
  paused?: "emptied" | "restored" | null;
  backups: SyncBackup[];
}

export interface SyncBackup {
  id: string;
  at: number;
  reason: "join" | "merge" | "replaced" | "restore";
  counts: SyncCounts;
}

/** See `DownloadToolsDto`: version strings of the tools found, null when missing. */
export interface DownloadTools {
  enabled: boolean;
  ytDlp?: string | null;
  aria2c?: string | null;
  ffmpeg?: string | null;
}

export type DownloadStatus =
  | "pending"
  | "resolving"
  | "downloading"
  | "paused"
  | "done"
  | "failed"
  | "stopped";

/** What the Downloads page's "all" controls ask the server to do (see `DownloadBulkRequest`). */
export type DownloadBulkAction = "pause" | "resume" | "retry" | "cancel" | "clear";

/** What starting a download sends (see `DownloadRequest`). */
export interface DownloadRequest {
  provider: string;
  url: string;
  data: string;
  linkId?: string;
  /** Replace a finished download's file; the server keeps the old one unless the new link checks out. */
  replace?: boolean;
}

/** A download on the server (see `DownloadDto`). */
export interface Download {
  id: number;
  provider: string;
  url: string;
  data: string;
  title: string;
  poster?: string | null;
  type?: string | null;
  season?: number | null;
  episode?: number | null;
  episodeName?: string | null;
  /** Both versions of an episode can be downloaded, as two rows; absent for everything else. */
  dub?: "Dubbed" | "Subbed" | null;
  mode: "auto" | "mirror";
  status: DownloadStatus;
  source?: string | null;
  quality?: string | null;
  bytesDone: number;
  bytesTotal: number;
  speed: number;
  eta?: number | null;
  /** Why it failed; on a `pending` row, why it waits before the server tries again by itself. */
  error?: string | null;
  fileName?: string | null;
  /** A `done` row whose file is no longer on the server's disk. */
  missing?: boolean;
  position: number;
  created: number;
  updated: number;
}

/** What changed since the previous event of one download stream connection (see `DownloadChanges`). */
export interface DownloadChanges {
  rows: Download[];
  removed: number[];
}

export const BOOKMARK_LISTS = ["watching", "planned", "completed", "dropped"] as const;

/** A file whose audio the server can convert for this browser (see `ConvertInfoDto`). */
export interface ConvertInfo {
  duration: number;
  /** Seconds the converted stream's times run ahead of the file's. */
  offset: number;
  audio: ConvertTrack[];
  videoRange?: VideoRange | null;
}

/** A picture with more than standard dynamic range. */
export type VideoRange = "DOLBY_VISION" | "HDR10" | "HLG";

export interface ConvertTrack {
  index: number;
  codec: string;
  channels?: number | null;
  lang?: string | null;
  title?: string | null;
  default: boolean;
  auxiliary: boolean;
}

/** A text subtitle track muxed into a Matroska stream (see `EmbeddedTrackDto`). */
export interface EmbeddedTrack {
  number: number;
  codec: string;
  ass: boolean;
  lang?: string | null;
  name?: string | null;
  header?: string | null;
  default: boolean;
  forced: boolean;
}

/** One block of an embedded track; times in milliseconds. */
export interface EmbeddedCue {
  track: number;
  start: number;
  duration: number;
  text: string;
}

export interface EmbeddedSubs {
  matroska: boolean | null;
  version: number;
  next: number;
  tracks?: EmbeddedTrack[] | null;
  cues: EmbeddedCue[];
}
