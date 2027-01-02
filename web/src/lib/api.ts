import type {
  Bookmark,
  BrowserStatus,
  CastFrame,
  ConvertInfo,
  ContinueEntry,
  Details,
  Download,
  DownloadBulkAction,
  DownloadChanges,
  DownloadRequest,
  DownloadTools,
  DeviceInfo,
  HistoryEntry,
  HomePage,
  HomeSection,
  Link,
  LocalFolderChange,
  LocalKind,
  LocalLibrary,
  LocalMatch,
  LocalPlace,
  LocalTitle,
  PlayRequest,
  PlayerCommand,
  PluginInfo,
  PluginSource,
  PrefEntry,
  ProgressRequest,
  Provider,
  SearchItem,
  Settings,
  SkipRange,
  Status,
  Stream,
  Subtitle,
  SyncStatus,
} from "./types";
import { content } from "./nsfw.svelte";

export class ApiError extends Error {
  constructor(
    message: string,
    readonly status: number,
  ) {
    super(message);
  }
}

async function request<T>(
  method: string,
  path: string,
  body?: unknown,
  signal?: AbortSignal,
): Promise<T> {
  const res = await fetch(path, {
    method,
    signal,
    headers: {
      ...(body === undefined ? {} : { "content-type": "application/json" }),
      ...(content.flag === null ? {} : { "x-show-nsfw": content.flag }),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  if (!res.ok) {
    if (res.status === 401 && !path.startsWith("/api/auth/"))
      window.dispatchEvent(new Event("auth-expired"));
    // A reverse proxy answers with a page of its own, which is not the server's JSON.
    let error: string | undefined;
    try {
      error = JSON.parse(text)?.error;
    } catch {
      // Not JSON.
    }
    throw new ApiError(error ?? (res.statusText || `HTTP ${res.status}`), res.status);
  }
  return (text ? JSON.parse(text) : null) as T;
}

const get = <T>(path: string, signal?: AbortSignal) => request<T>("GET", path, undefined, signal);
const post = <T>(path: string, body?: unknown) => request<T>("POST", path, body ?? {});
const put = <T>(path: string, body: unknown) => request<T>("PUT", path, body);
const q = (params: Record<string, string>) => new URLSearchParams(params).toString();
/** Query for EventSource calls, which can't send the `X-Show-NSFW` header. */
const withNsfw = (params: Record<string, string>) =>
  q(content.flag === null ? params : { ...params, nsfw: content.flag });

export interface DeviceAuthorization {
  userCode: string;
  deviceCode: string;
  verificationUri: string;
  expiresIn: number;
  interval: number;
  /** The /activate link with the code filled in. */
  verificationUriComplete: string;
}
export interface AuthSession {
  id: string;
  name: string;
  createdAt: number;
  expiresAt: number;
  current: boolean;
}

export interface AuthStatus {
  authed: boolean;
  loopback: boolean;
  serverName: string;
  /** Direct password sign-in is available. */
  passwordSet?: boolean;
  /** Nobody is signed in, so the server log shows a one-time sign-in link. */
  claimable?: boolean;
}
/** A pending device sign-in, as shown to the person approving it. */
export interface DeviceRequest {
  deviceName: string;
  address: string;
  requestedAt: number;
}

/** A sign-in waiting on this device's approval: pick `userCode` out of `choices` (the real code plus decoys). */
export interface PendingDevice {
  id: string;
  deviceName: string;
  address: string;
  requestedAt: number;
  choices: string[];
}

export const api = {
  authStatus: () => get<AuthStatus>("/api/auth/status"),
  /** Whether the server answers at all. Asks for something it gives without a sign-in. */
  reachable: () =>
    fetch("/api/auth/status", { signal: AbortSignal.timeout(5000) }).then(
      (res) => res.ok,
      () => false,
    ),
  startSignIn: (deviceName: string) =>
    post<DeviceAuthorization>("/api/auth/device", { deviceName }),
  pollSignIn: (deviceCode: string) =>
    post<{ status: string }>("/api/auth/device/poll", { deviceCode }),
  login: (password: string, deviceName: string) =>
    post("/api/auth/login", { password, deviceName }),
  claim: (code: string, deviceName: string) => post("/api/auth/claim", { code, deviceName }),
  lookupDevice: (userCode: string) => post<DeviceRequest>("/api/auth/device/lookup", { userCode }),
  approveDevice: (userCode: string, approve: boolean) =>
    post("/api/auth/device/approve", { userCode, approve }),
  pendingDevices: () => get<PendingDevice[]>("/api/auth/device/pending"),
  /** A wrong pick declines the request and fails with 410. */
  confirmDevice: (id: string, userCode: string) =>
    post<{ ok: true; deviceName: string }>("/api/auth/device/confirm", { id, userCode }),
  declineDevice: (id: string) => post("/api/auth/device/confirm", { id, decline: true }),
  setPassword: (password: string, currentPassword?: string) =>
    put("/api/auth/password", currentPassword ? { password, currentPassword } : { password }),
  logout: () => post("/api/auth/logout"),
  sync: () => get<SyncStatus>("/api/sync"),
  syncConnect: (url: string, key: string) => post<SyncStatus>("/api/sync/connect", { url, key }),
  /** `hub`: its data in place of this server's; `merge`: both together. */
  syncJoin: (use: "hub" | "merge", keepProfiles = false) =>
    post<SyncStatus>("/api/sync/join", { use, keepProfiles }),
  syncNow: () => post<SyncStatus>("/api/sync/now"),
  syncReplaceHub: () => post<SyncStatus>("/api/sync/replace-hub"),
  syncRestore: (id: string) => post<SyncStatus>("/api/sync/restore", { id }),
  syncDisconnect: () => post<SyncStatus>("/api/sync/disconnect"),
  sessions: () => get<AuthSession[]>("/api/auth/sessions"),
  revokeSession: (id: string) => request("DELETE", `/api/auth/sessions/${encodeURIComponent(id)}`),
  revokeAll: () => post("/api/auth/revoke-all"),
  status: () => get<Status>("/api/status"),

  providers: () => get<Provider[]>("/api/providers"),
  homeSections: (provider: string) =>
    get<HomeSection[]>(`/api/providers/${encodeURIComponent(provider)}/home`),
  homeRow: (provider: string, section: number, page = 1) =>
    get<HomePage>(`/api/providers/${encodeURIComponent(provider)}/home/${section}?page=${page}`),
  /** With `play`, the data of what's about to be played, a downloaded episode is answered at once (`partial`). */
  details: (provider: string, url: string, signal?: AbortSignal, play?: string) =>
    get<Details>(`/api/load?${q({ provider, url, ...(play ? { play } : {}) })}`, signal),

  play: (body: PlayRequest) => post("/api/play", body),
  player: (cmd: string, body: Record<string, unknown> = {}) => post(`/api/player/${cmd}`, body),

  // Casting: the same play and commands, on any connected device ("mpv" is the server's).
  castDevices: () => get<DeviceInfo[]>("/api/cast/devices"),
  castPlay: (device: string, body: PlayRequest, from?: string) =>
    post(`/api/cast/${encodeURIComponent(device)}/play${from ? `?${q({ from })}` : ""}`, body),
  castCommand: (device: string, cmd: string, body: PlayerCommand = {}) =>
    post(`/api/cast/${encodeURIComponent(device)}/${cmd}`, body),

  // Playing in the browser: the same endpoints the phone app's player uses.
  stream: (link: string) => get<Stream>(`/api/stream?${q({ link })}`),
  /** Length and audio tracks of a proxied file, when the server can convert its audio to AAC. */
  convertInfo: (stream: string) => get<ConvertInfo>(`/api/convert/info?${q({ stream })}`),
  convertUrl: (stream: string, start: number, audio: number, session: string) =>
    `/api/convert?${q({ stream, start: start.toFixed(3), audio: String(audio), session })}`,
  subtitleUrl: (id: string) => `/api/subtitle?${q({ id })}`,
  resume: (provider: string, data: string) =>
    get<{ position?: number | null }>(`/api/resume?${q({ provider, data })}`),
  progress: (req: ProgressRequest) => post("/api/progress", req),
  /** Survives the page closing, for the last save. */
  progressBeacon: (req: ProgressRequest) =>
    navigator.sendBeacon?.(
      "/api/progress",
      new Blob([JSON.stringify(req)], { type: "application/json" }),
    ),
  reportLink: (link: string, success: boolean) => post("/api/links/report", { link, success }),
  skips: (p: {
    episode: number;
    duration: number;
    malId?: number | null;
    aniListId?: number | null;
    imdbId?: string | null;
    season?: number | null;
  }) =>
    get<SkipRange[]>(
      `/api/skips?${q({
        episode: String(p.episode),
        duration: String(p.duration),
        ...(p.malId != null ? { malId: String(p.malId) } : {}),
        ...(p.aniListId != null ? { aniListId: String(p.aniListId) } : {}),
        ...(p.imdbId ? { imdbId: p.imdbId } : {}),
        ...(p.season != null ? { season: String(p.season) } : {}),
      })}`,
    ),

  history: () => get<HistoryEntry[]>("/api/history"),
  deleteHistory: (provider: string, url: string) =>
    request("DELETE", `/api/history?${q({ provider, url })}`),
  clearHistory: () => request("DELETE", "/api/history/all"),
  continueWatching: () => get<ContinueEntry[]>("/api/continue"),
  setWatched: (provider: string, url: string, data: string, watched: boolean) =>
    post("/api/progress", { provider, url, data, watched }),
  /** Several episodes of a title at once, in play order. */
  setWatchedAll: (provider: string, url: string, data: string[], watched: boolean) =>
    post("/api/progress/marks", { provider, url, data, watched }),
  bookmarks: () => get<Bookmark[]>("/api/bookmarks"),
  setBookmark: (b: {
    provider: string;
    url: string;
    title: string;
    poster: string | null;
    type: string;
    list: string | null;
  }) => post("/api/bookmarks", b),

  downloads: () => get<Download[]>(`/api/downloads?${withNsfw({})}`),
  /** With a link id (from the sources sheet) that link is downloaded; otherwise the download profile picks. */
  download: (body: DownloadRequest) => post<Download>("/api/downloads", body),
  downloadAction: (id: number, action: "pause" | "resume" | "retry" | "cancel") =>
    post(`/api/downloads/${id}/${action}`),
  deleteDownload: (id: number, files: boolean) =>
    request("DELETE", `/api/downloads/${id}${files ? "?files=1" : ""}`),
  reorderDownloads: (ids: number[]) => put("/api/downloads/order", ids),
  /** One action on several downloads at once; resolves to how many it changed. */
  bulkDownloads: (action: DownloadBulkAction, ids: number[]) =>
    post<{ changed: number }>("/api/downloads/bulk", { action, ids }),
  /** A link can't send the `X-Show-NSFW` header either, so the choice goes in the query. */
  downloadFileUrl: (id: number, attachment = false) => {
    const query = withNsfw(attachment ? { download: "1" } : {});
    return `/api/downloads/${id}/file${query ? `?${query}` : ""}`;
  },
  /** Makes the server look for its tools again. One too old for that reports what it found when it started. */
  downloadTools: async (): Promise<DownloadTools> => {
    try {
      return await request<DownloadTools>("POST", "/api/downloads/tools");
    } catch (e) {
      if (!(e instanceof ApiError && (e.status === 404 || e.status === 405))) throw e;
      return (await get<Status>("/api/status")).downloads ?? { enabled: false };
    }
  },

  local: () => get<LocalLibrary>("/api/local"),
  scanLocal: () => post<LocalLibrary>("/api/local/scan"),
  /** Looks for a folder on the server; without a place, where to start. */
  browseLocal: (at: string | null) =>
    get<LocalPlace>(`/api/local/browse${at === null ? "" : `?${q({ at })}`}`),
  addLocalFolder: (location: string, kind: LocalKind) =>
    post<LocalLibrary>("/api/local/folders", { location, kind }),
  changeLocalFolder: (id: number, change: LocalFolderChange) =>
    put<LocalLibrary>(`/api/local/folders/${id}`, change),
  orderLocalFolders: (ids: number[]) => put<LocalLibrary>("/api/local/folders/order", ids),
  removeLocalFolder: (id: number) => request<LocalLibrary>("DELETE", `/api/local/folders/${id}`),
  localTitles: () => get<LocalTitle[]>("/api/local/titles"),
  /** What TMDB has that a title could be, by its own name unless there is a query. */
  localMatches: (id: number, query: string, signal?: AbortSignal) =>
    get<LocalMatch[]>(
      `/api/local/titles/${id}/matches${query ? `?${q({ q: query })}` : ""}`,
      signal,
    ),
  /** Null says that TMDB doesn't have it. */
  pickLocalMatch: (id: number, tmdbId: number | null) =>
    put<LocalLibrary>(`/api/local/titles/${id}/match`, { tmdbId }),
  matchLocalAgain: (id: number) =>
    put<LocalLibrary>(`/api/local/titles/${id}/match`, { again: true }),

  settings: () => get<Settings>("/api/settings"),
  saveSettings: (s: Partial<Settings>) => put<Settings>("/api/settings", s),
  plugins: () => get<PluginInfo[]>("/api/plugins"),
  rebuild: (modules?: string[]) => post("/api/plugins/rebuild", { modules }),
  buildLog: async () => (await fetch("/api/plugins/build-log")).text(),
  pluginSource: () => get<PluginSource>("/api/plugins/source"),
  addRepository: (url: string) => post<PluginSource>("/api/plugins/repositories", { url }),
  checkUpdates: () => post<PluginSource>("/api/plugins/check-updates"),
  updatePlugins: (modules?: string[]) =>
    post<{ failed: Record<string, string>; source: PluginSource }>("/api/plugins/update", {
      modules,
    }),
  rollbackPlugin: (name: string) =>
    post<PluginSource>(`/api/plugins/${encodeURIComponent(name)}/rollback`),
  setPluginEnabled: (name: string, enabled: boolean) =>
    put(`/api/plugins/${encodeURIComponent(name)}/enabled`, { enabled }),
  pluginSettings: (name: string) =>
    get<{ files: Record<string, PrefEntry[]> }>(
      `/api/plugins/${encodeURIComponent(name)}/settings`,
    ),
  browser: () => get<BrowserStatus>("/api/browser"),
  solveCheck: (id: string) =>
    post<BrowserStatus>(`/api/browser/checks/${encodeURIComponent(id)}/solve`),
  dismissCheck: (id: string) =>
    request<BrowserStatus>("DELETE", `/api/browser/checks/${encodeURIComponent(id)}`),
  stopBrowser: () => post<BrowserStatus>("/api/browser/stop"),
  forgetClearance: (host: string) =>
    request<BrowserStatus>("DELETE", `/api/browser/clearances?${q({ host })}`),
  savePluginSettings: (name: string, files: Record<string, PrefEntry[]>) =>
    put<{ files: Record<string, PrefEntry[]> }>(
      `/api/plugins/${encodeURIComponent(name)}/settings`,
      { files },
    ),
};

/** Streams search results provider by provider. Returns a function that stops the stream. */
export function streamSearch(
  query: string,
  handlers: {
    results: (provider: string, items: SearchItem[]) => void;
    error: (provider: string, error: string) => void;
    /** The server couldn't be reached, or stopped answering before the end; `done` follows. */
    lost?: () => void;
    done: () => void;
  },
  provider?: string,
): () => void {
  const es = new EventSource(
    `/api/search?${withNsfw(provider ? { q: query, providers: provider } : { q: query })}`,
  );
  es.addEventListener("results", (e) => {
    const d = JSON.parse((e as MessageEvent).data);
    handlers.results(d.provider, d.items);
  });
  es.addEventListener("error", (e) => {
    const data = (e as MessageEvent).data;
    if (data) {
      const d = JSON.parse(data);
      handlers.error(d.provider, d.error);
    } else {
      es.close();
      handlers.lost?.();
      handlers.done();
    }
  });
  es.addEventListener("done", () => {
    es.close();
    handlers.done();
  });
  return () => es.close();
}

/** Streams the links and subtitles of one episode as the provider finds them. */
export function streamLinks(
  provider: string,
  data: string,
  handlers: {
    link: (l: Link) => void;
    subtitle: (s: Subtitle) => void;
    error: (message: string) => void;
    /** Called instead of `done` when the server couldn't be reached, or stopped answering before the end. */
    lost?: () => void;
    done: () => void;
  },
  fresh = false,
): () => void {
  const es = new EventSource(
    `/api/links?${withNsfw(fresh ? { provider, data, fresh: "1" } : { provider, data })}`,
  );
  es.addEventListener("link", (e) => handlers.link(JSON.parse((e as MessageEvent).data)));
  es.addEventListener("subtitle", (e) => handlers.subtitle(JSON.parse((e as MessageEvent).data)));
  es.addEventListener("error", (e) => {
    const data = (e as MessageEvent).data;
    if (data) handlers.error(JSON.parse(data).error);
    else {
      es.close();
      (handlers.lost ?? handlers.done)();
    }
  });
  es.addEventListener("done", () => {
    es.close();
    handlers.done();
  });
  return () => es.close();
}

/** The server sends a ping after 15 s without a change, so this much silence means the connection is dead. */
const DOWNLOADS_SILENCE_MS = 40_000;

/**
 * The server's download list each time it changes. The server sends the whole list first and only the changes after
 * that (an older one sends the whole list every time); either way `onList` gets the complete, ordered list.
 * EventSource retries on its own after a network drop, but gives up (readyState CLOSED) on an HTTP error or a
 * restarting server, and never notices a connection that died without being closed; then this reconnects with a growing
 * delay (capped at 15 s). `onConnected` reports whether the stream is currently up. Returns a stop function.
 */
export function streamDownloads(
  onList: (list: Download[]) => void,
  onConnected?: (connected: boolean) => void,
): () => void {
  let es: EventSource | null = null;
  let stopped = false;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let silence: ReturnType<typeof setTimeout> | undefined;
  let delay = 1000;
  /** Whether the server has been asked why it closed the stream, so one outage doesn't ask on every retry. */
  let asked = false;
  /** EventSource hides the status; an ordinary request lets a signed-out session show itself as one. */
  const askWhy = () => {
    if (asked) return;
    asked = true;
    api.downloads().catch((e) => {
      // No answer from the server itself (down, or a proxy standing in for it): ask again next time.
      if (!(e instanceof ApiError) || e.status >= 500) asked = false;
    });
  };
  const connect = () => {
    const src = new EventSource(`/api/downloads/events?${withNsfw({ delta: "1" })}`);
    es = src;
    /** This connection's rows as the server last sent them, which its changes apply to; null without a good list. */
    let rows: Map<number, Download> | null = null;
    const reconnect = () => {
      clearTimeout(silence);
      src.close();
      retry = setTimeout(connect, delay);
      delay = Math.min(delay * 2, 15_000);
    };
    const drop = () => {
      onConnected?.(false);
      reconnect();
    };
    const heard = () => {
      clearTimeout(silence);
      silence = setTimeout(drop, DOWNLOADS_SILENCE_MS);
    };
    const publish = () =>
      onList([...rows!.values()].sort((a, b) => a.position - b.position || a.id - b.id));
    src.onopen = () => {
      delay = 1000;
      asked = false;
      heard();
      onConnected?.(true);
    };
    src.addEventListener("ping", heard);
    src.addEventListener("downloads", (e) => {
      heard();
      try {
        const list: Download[] = JSON.parse((e as MessageEvent).data);
        rows = new Map(list.map((d) => [d.id, d]));
        publish();
      } catch {
        // A malformed frame; the next whole list replaces it, and changes can't apply until then.
        rows = null;
      }
    });
    src.addEventListener("changes", (e) => {
      heard();
      try {
        const changes: DownloadChanges = JSON.parse((e as MessageEvent).data);
        if (!rows) throw new Error("Changes without a list");
        for (const d of changes.rows) rows.set(d.id, d);
        for (const id of changes.removed) rows.delete(id);
        publish();
      } catch {
        // Skipping it would leave the list wrong for good; a new connection starts with the whole list.
        drop();
      }
    });
    src.onerror = () => {
      if (stopped) return;
      onConnected?.(false);
      clearTimeout(silence);
      // Otherwise the browser is already retrying.
      if (src.readyState !== EventSource.CLOSED) return;
      askWhy();
      reconnect();
    };
  };
  connect();
  return () => {
    stopped = true;
    clearTimeout(retry);
    clearTimeout(silence);
    es?.close();
  };
}

/**
 * The casting socket (/api/cast): says hello on every (re)connect, then passes frames both ways. Reconnects after a
 * drop until stopped.
 */
export function castSocket(
  hello: () => CastFrame,
  onFrame: (f: CastFrame) => void,
  onOpen: (open: boolean) => void,
): { send(f: CastFrame): void; stop(): void } {
  let ws: WebSocket | null = null;
  let stopped = false;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let replaced = false;
  const REPLACED = "Replaced by a newer connection"; // the server's close reason (api/Routes.kt)
  const connect = () => {
    const proto = location.protocol === "https:" ? "wss" : "ws";
    const sock = new WebSocket(`${proto}://${location.host}/api/cast`);
    ws = sock;
    sock.onopen = () => {
      sock.send(JSON.stringify(hello()));
      onOpen(true);
    };
    sock.onmessage = (e) => onFrame(JSON.parse(e.data));
    sock.onclose = (e) => {
      if (ws !== sock) return;
      onOpen(false);
      if (stopped) return;
      // Another tab of this browser (same device id) took over the slot. Reconnecting at once would just take it
      // back and the two tabs would bump each other forever; wait until this tab is shown again.
      replaced = e.reason === REPLACED;
      if (!replaced) retry = setTimeout(connect, 1500);
    };
  };
  const onVisible = () => {
    if (replaced && !stopped && document.visibilityState === "visible") {
      replaced = false;
      connect();
    }
  };
  document.addEventListener("visibilitychange", onVisible);
  connect();
  return {
    send(f) {
      if (ws?.readyState === 1) ws.send(JSON.stringify(f));
    },
    stop() {
      stopped = true;
      clearTimeout(retry);
      document.removeEventListener("visibilitychange", onVisible);
      ws?.close();
    },
  };
}

/** Route to a title's details page. URLs are long, so they go in the query string. */
export const titleHref = (provider: string, url: string) => `/title?${q({ provider, url })}`;

export function formatTime(seconds: number): string {
  if (!isFinite(seconds) || seconds < 0) seconds = 0;
  const s = Math.floor(seconds % 60);
  const m = Math.floor((seconds / 60) % 60);
  const h = Math.floor(seconds / 3600);
  const mm = h ? String(m).padStart(2, "0") : String(m);
  return `${h ? h + ":" : ""}${mm}:${String(s).padStart(2, "0")}`;
}

/** The episode's number where a list shows it by itself; one without is numbered by its place. */
export function episodeNumber(e: { episode: number | null }, index: number) {
  return e.episode ?? index + 1;
}

export function seasonName(
  seasons: { season: number; name: string | null; displaySeason: number | null }[],
  n: number,
) {
  const season = seasons.find((s) => s.season === n);
  return season?.name ?? (n === 0 ? "Episodes" : `Season ${season?.displaySeason ?? n}`);
}

/** How far an episode was watched, how long it is and when it is or was out, on one line. */
export function episodeMeta(
  e: {
    runtime: number | null;
    date: number | null;
    progress?: { position: number; duration: number; watched: boolean } | null;
  },
  /** Left out for what is playing, whose timeline says it. */
  left = true,
  now = Date.now(),
) {
  const p = e.progress;
  const date = e.date ? new Date(e.date).toLocaleDateString() : "";
  return [
    p?.watched ? "Watched" : "",
    left && p && !p.watched && p.position > 30
      ? p.duration > p.position
        ? `${formatTime(p.duration - p.position)} left`
        : `${formatTime(p.position)} watched`
      : "",
    e.runtime ? `${e.runtime} min` : "",
    date && e.date! > now ? `Airs ${date}` : date,
  ]
    .filter(Boolean)
    .join(" · ");
}

export function episodeLabel(
  e: { season: number | null; episode: number | null; name: string | null },
  index: number,
) {
  const num = [
    e.season != null ? `S${e.season}` : "",
    e.episode != null ? `E${e.episode}` : "",
  ].join("");
  return [num, e.name ?? ""].filter(Boolean).join(" · ") || `Episode ${index + 1}`;
}

/**
 * A saved label taken apart for a card that shows the two on lines of their own: "S1 E3" and "The Journey". The server
 * and the Android app save ": " where `episodeLabel` has " · ". Same cases as `Labels.split` in `shared/`.
 */
export function splitEpisodeLabel(label: string | null | undefined): {
  number: string | null;
  name: string | null;
} {
  if (!label?.trim()) return { number: null, name: null };
  const m = /^(?=[SE]\d)(S\d+)?(E\d+)?(?:(?:: | · )(.*))?$/s.exec(label);
  if (!m) return { number: null, name: label };
  return { number: [m[1], m[2]].filter(Boolean).join(" "), name: m[3]?.trim() ? m[3] : null };
}
