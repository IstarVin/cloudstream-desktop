import { api } from "../api";
import { trackName } from "../link-text";
import type { ConvertInfo, EmbeddedTrack, Stream } from "../types";
import { ConvertedStream } from "./converted";
import { stopsDash } from "./dash-errors";
import { clearKeyHls } from "./hls-clearkey";
import { SegmentFailures } from "./hls-errors";
import { type MediaDetails, probedDetails, streamRange } from "./media";
import { type MkvSubs, watchMkvSubs } from "./mkv-subs";
import type { SubtitleLine } from "./subtitle-lines";

export interface AudioTrack {
  id: number;
  label: string;
  selected: boolean;
  /** What the stream says about the track, for choosing the original audio. */
  lang?: string;
  default?: boolean;
  main?: boolean;
  dub?: boolean;
  auxiliary?: boolean;
}

/** A rendition of an adaptive stream; quality is otherwise chosen by link, as on the phone. */
export interface Level {
  id: number;
  height: number;
  label: string;
}

/** A subtitle track inside the stream itself (HLS/DASH renditions, or muxed into an MKV). */
export interface EmbeddedSub {
  id: number;
  label: string;
  /** Language and flags, known for MKV tracks. */
  lang?: string;
  default?: boolean;
  forced?: boolean;
}

export interface EngineCallbacks {
  /** The stream can't play: the session falls back to the next link. */
  onFatal: (reason: string) => void;
  /** Audio tracks, levels or embedded subtitles changed. */
  onTracks: () => void;
}

/** One stream attached to the `<video>`, whatever plays it: hls.js, dash.js, the browser itself, or the server's conversion. */
export interface Engine {
  readonly kind: "hls" | "dash" | "native" | "converted";
  audioTracks(): AudioTrack[];
  setAudio(id: number): void;
  levels(): Level[];
  /** The chosen level, or -1 for automatic. */
  level(): number;
  setLevel(id: number): void;
  embeddedSubs(): EmbeddedSub[];
  /** Shows an embedded subtitle, or none with -1. */
  setEmbeddedSub(id: number): void;
  /** The embedded subtitle's text track when the player draws its cues itself (MKV text); null otherwise. */
  embeddedTextTrack?(): TextTrack | null;
  /** Shows an embedded ASS subtitle [delay] ms after its times in the file. */
  setAssDelay?(delay: number): void;
  /** What the embedded ASS subtitle on screen says so far; null for any other. */
  assLines?(): SubtitleLine[] | null;
  /** The picture and the sound playing now, as far as the stream says; a plain file says nothing here. */
  details?(): MediaDetails;
  destroy(): void;
}

const hexToB64Url = (hex: string) =>
  btoa(String.fromCharCode(...(hex.match(/../g) ?? []).map((h) => parseInt(h, 16))))
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/, "");

/** A ClearKey license answered locally, like the phone's `ClearKeyCallback`. */
function clearKeyLicense(kidHex: string, keyHex: string) {
  return JSON.stringify({
    keys: [{ kty: "oct", kid: hexToB64Url(kidHex), k: hexToB64Url(keyHex) }],
    type: "temporary",
  });
}

/** Fetches the library that plays links of this [type] ahead of time, so it's there once the stream is. */
export function preload(type: string) {
  const library =
    type === "M3U8" ? import("hls.js") : type === "DASH" ? import("dashjs") : undefined;
  library?.catch(() => {});
}

export interface AttachOptions {
  /**
   * Whether the stream is still wanted, asked after the waits in between (the library, a DASH manifest). If not, the
   * video is left alone, since something else may play on it by then, and there is no engine.
   */
  wanted?: () => boolean;
  /** dash.js starts playback itself unless told not to; the others leave it to the caller. */
  autoplay?: boolean;
  /** Whether there are other links to go on with. A host that doesn't answer at all isn't worth another try then. */
  others?: boolean;
}

export async function attach(
  video: HTMLVideoElement,
  stream: Stream,
  startAt: number,
  cb: EngineCallbacks,
  { wanted = () => true, autoplay = true, others = false }: AttachOptions = {},
): Promise<Engine | null> {
  if (stream.type === "M3U8") {
    const { default: Hls } = await import("hls.js");
    if (!wanted()) return null;
    // Safari on the iPhone plays HLS itself.
    return Hls.isSupported()
      ? attachHls(Hls, video, stream, startAt, cb, others)
      : attachNative(video, stream.url, startAt, cb);
  }
  if (stream.type === "DASH") {
    const dashjs = await import("dashjs");
    const key = stream.clearKey;
    const kid = key ? (key.kid ?? (await manifestKid(stream.url))) : null;
    if (!wanted()) return null;
    return attachDash(dashjs, video, stream, startAt, cb, autoplay, others, kid);
  }
  // A plain file through the proxy may be an MKV, whose own subtitles the server reads out for the browser.
  return attachNative(video, stream.url, startAt, cb, stream.proxied && stream.type === "VIDEO");
}

/** Playback errors from the `<video>` itself; hls.js and dash.js report their own. */
function videoErrors(video: HTMLVideoElement, cb: EngineCallbacks) {
  const onError = () => {
    const e = video.error;
    if (!e) return;
    const reason =
      e.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED
        ? "This browser can't play this format"
        : e.message || `Media error ${e.code}`;
    cb.onFatal(reason);
  };
  video.addEventListener("error", onError);
  return () => video.removeEventListener("error", onError);
}

const mkvLabel = (t: EmbeddedTrack, i: number) =>
  [trackName(t.name, t.lang, i + 1, "Subtitle"), t.forced && "(forced)"].filter(Boolean).join(" ");

/** The parts of an engine that show an MKV's own subtitles; without [mkv] there are none. */
const mkvEngine = (
  mkv: MkvSubs | null,
): Pick<
  Engine,
  "embeddedSubs" | "setEmbeddedSub" | "embeddedTextTrack" | "setAssDelay" | "assLines"
> => ({
  embeddedSubs: () =>
    (mkv?.tracks() ?? []).map((t, i) => ({
      id: i,
      label: mkvLabel(t, i),
      lang: t.lang ?? undefined,
      default: t.default,
      forced: t.forced,
    })),
  setEmbeddedSub: (id) => mkv?.select(id),
  embeddedTextTrack: () => mkv?.textTrack() ?? null,
  setAssDelay: (delay) => mkv?.setAssDelay(delay),
  assLines: () => mkv?.assLines() ?? null,
});

/** The audio tracks of a file the server converts, as the player lists them. */
export const convertedTracks = (info: ConvertInfo, selected: number): AudioTrack[] =>
  info.audio.map((t, i) => ({
    id: t.index,
    label: trackName(t.title, t.lang, i + 1),
    selected: t.index === selected,
    lang: t.lang ?? undefined,
    default: t.default,
    auxiliary: t.auxiliary,
  }));

/** [stream] with its audio converted by the server, for a file whose sound this browser can't decode. */
export function attachConverted(
  video: HTMLVideoElement,
  stream: Stream,
  info: ConvertInfo,
  startAt: number,
  audio: number,
  cb: EngineCallbacks,
): Engine {
  const off = videoErrors(video, cb);
  // The server reads the file through the same proxied URL, so its subtitles are found the same way.
  const mkv = watchMkvSubs(video, stream.url, cb.onTracks, mkvLabel);
  // Tells the server which of its conversions a new request replaces. (randomUUID needs HTTPS.)
  const session = [...crypto.getRandomValues(new Uint8Array(12))]
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
  let selected = audio;
  const converted = new ConvertedStream(
    video,
    info,
    startAt,
    audio,
    (start, track) => api.convertUrl(stream.url, start, track, session),
    cb.onFatal,
  );
  return {
    kind: "converted",
    audioTracks: () => convertedTracks(info, selected),
    setAudio(id) {
      selected = id;
      converted.setAudio(id);
    },
    levels: () => [],
    level: () => -1,
    setLevel: () => {},
    // The file's own sound, not the AAC it's heard as.
    details: () => probedDetails(info, selected),
    ...mkvEngine(mkv),
    destroy() {
      off();
      mkv.destroy();
      converted.destroy();
      video.removeAttribute("src");
      video.load();
    },
  };
}

function attachNative(
  video: HTMLVideoElement,
  url: string,
  startAt: number,
  cb: EngineCallbacks,
  embedded = false,
): Engine {
  const off = videoErrors(video, cb);
  const mkv = embedded ? watchMkvSubs(video, url, cb.onTracks, mkvLabel) : null;
  const seek = () => {
    // Unless the viewer has moved it while it loaded.
    if (startAt > 0 && video.currentTime === 0) video.currentTime = startAt;
  };
  video.addEventListener("loadedmetadata", seek, { once: true });
  video.src = url;
  return {
    kind: "native",
    audioTracks: () => [],
    setAudio: () => {},
    levels: () => [],
    level: () => -1,
    setLevel: () => {},
    ...mkvEngine(mkv),
    destroy() {
      off();
      mkv?.destroy();
      video.removeEventListener("loadedmetadata", seek);
      video.removeAttribute("src");
      video.load();
    },
  };
}

/** A decode error this long after the last one is a new hiccup, not the same spot failing again. */
const RECOVER_AGAIN_MS = 30_000;

/** A failure that took this long to come means that the host doesn't answer at all. */
const SILENT_MS = 5_000;

function attachHls(
  Hls: typeof import("hls.js").default,
  video: HTMLVideoElement,
  stream: Stream,
  startAt: number,
  cb: EngineCallbacks,
  others: boolean,
): Engine {
  const key = stream.clearKey;
  const { manifestLoadPolicy, fragLoadPolicy } = Hls.DefaultConfig;
  const asked = performance.now();
  const hls = new Hls({
    ...(key?.kid ? {} : clearKeyHls(Hls)),
    startPosition: startAt > 0 ? startAt : -1,
    backBufferLength: 30,
    maxBufferLength: 60,
    maxMaxBufferLength: 120,
    manifestLoadPolicy: {
      default: {
        ...manifestLoadPolicy.default,
        errorRetry: {
          maxNumRetry: 1,
          retryDelayMs: 1000,
          maxRetryDelayMs: 1000,
          shouldRetry: (_config, _count, _timeout, _response, retry) =>
            retry && !(others && performance.now() - asked > SILENT_MS),
        },
      },
    },
    fragLoadPolicy: {
      default: {
        ...fragLoadPolicy.default,
        // Another quality gets its turn after two more tries. A segment that none of them has is asked for again for as
        // long as the buffer lasts; with nothing left to play, [failures] gives up long before that.
        errorRetry: {
          maxNumRetry: 40,
          retryDelayMs: 1000,
          maxRetryDelayMs: 3000,
          shouldRetry: (_config, count, _timeout, _response, retry) => retry && count < 2,
        },
      },
    },
    ...(key?.kid
      ? {
          emeEnabled: true,
          drmSystems: {
            "org.w3.clearkey": {
              licenseUrl: `data:application/json,${encodeURIComponent(clearKeyLicense(key.kid, key.key))}`,
            },
          },
        }
      : {}),
  });
  let recovered = -Infinity;
  const failures = new SegmentFailures();
  hls.on(Hls.Events.FRAG_BUFFERED, (_, { frag }) => failures.loaded(frag.type));
  hls.on(Hls.Events.ERROR, (_, data) => {
    if (!data.fatal) {
      if (!failures.tooMany(data, video.readyState < video.HAVE_FUTURE_DATA)) return;
      hls.stopLoad();
      cb.onFatal(data.details);
      return;
    }
    // A decode hiccup is often recoverable; one that comes straight back, or anything else, moves on to the next link.
    const now = performance.now();
    if (data.type === Hls.ErrorTypes.MEDIA_ERROR && now - recovered > RECOVER_AGAIN_MS) {
      recovered = now;
      hls.recoverMediaError();
      return;
    }
    cb.onFatal(data.details);
  });
  for (const ev of [
    Hls.Events.MANIFEST_PARSED,
    Hls.Events.AUDIO_TRACKS_UPDATED,
    Hls.Events.AUDIO_TRACK_SWITCHED,
    Hls.Events.LEVEL_SWITCHED,
    Hls.Events.SUBTITLE_TRACK_SWITCH,
  ])
    hls.on(ev, () => cb.onTracks());
  // hls.js applies its own subtitle choice (none) right after this event, which would undo one made inside it.
  let destroyed = false;
  hls.on(Hls.Events.SUBTITLE_TRACKS_UPDATED, () =>
    queueMicrotask(() => {
      if (!destroyed) cb.onTracks();
    }),
  );
  hls.subtitleDisplay = false;
  hls.subtitleTrack = -1;
  hls.loadSource(stream.url);
  hls.attachMedia(video);
  let chosen = -1;
  return {
    kind: "hls",
    audioTracks: () =>
      hls.audioTracks.map((t, i) => ({
        id: i,
        label: trackName(t.name, t.lang, i + 1),
        selected: i === hls.audioTrack,
        lang: t.lang || undefined,
        default: t.default,
        auxiliary: /describes-video|commentary/i.test(t.attrs?.CHARACTERISTICS ?? ""),
      })),
    setAudio: (id) => (hls.audioTrack = id),
    levels: () =>
      hls.levels
        .map((l, i) => ({
          id: i,
          height: l.height,
          label: l.height ? `${l.height}p` : `${Math.round(l.bitrate / 1000)} kbps`,
        }))
        .sort((a, b) => b.height - a.height),
    level: () => chosen,
    setLevel(id) {
      chosen = id;
      hls.nextLevel = id;
      cb.onTracks();
    },
    details() {
      const level = hls.levels[hls.currentLevel];
      const track = hls.audioTracks[hls.audioTrack];
      const transfer = level?.videoRange;
      return {
        range: streamRange(
          `${level?.videoCodec ?? ""},${level?.attrs["SUPPLEMENTAL-CODECS"] ?? ""}`,
          transfer === "SDR" ? null : transfer,
        ),
        lang: track?.lang,
        channels: track?.channels,
        codec: track?.audioCodec ?? level?.audioCodec,
      };
    },
    embeddedSubs: () =>
      hls.subtitleTracks.map((t, i) => ({
        id: i,
        label: trackName(t.name, t.lang, i + 1, "Subtitle"),
        lang: t.lang || undefined,
        default: t.default,
        forced: t.forced,
      })),
    setEmbeddedSub(id) {
      hls.subtitleTrack = id;
      hls.subtitleDisplay = id >= 0;
    },
    destroy() {
      destroyed = true;
      hls.destroy();
      video.removeAttribute("src");
      video.load();
    },
  };
}

/** A descriptor of a DASH manifest. */
interface DashProperty {
  schemeIdUri?: string;
  value?: string;
}

/** Reads the content's key id from the manifest, for a ClearKey link that doesn't name one. */
async function manifestKid(url: string): Promise<string | null> {
  try {
    const text = await (await fetch(url)).text();
    return /default_KID="([0-9a-fA-F-]{32,36})"/.exec(text)?.[1]?.replace(/-/g, "") ?? null;
  } catch {
    return null;
  }
}

function attachDash(
  dashjs: typeof import("dashjs"),
  video: HTMLVideoElement,
  stream: Stream,
  startAt: number,
  cb: EngineCallbacks,
  autoplay: boolean,
  others: boolean,
  /** The id of the content's ClearKey key, when it has one. */
  kid: string | null,
): Engine {
  const player = dashjs.MediaPlayer().create();
  if (kid && stream.clearKey)
    player.setProtectionData({
      "org.w3.clearkey": {
        clearkeys: { [hexToB64Url(kid)]: hexToB64Url(stream.clearKey.key) },
      },
    });
  player.updateSettings({
    streaming: {
      buffer: { bufferTimeAtTopQuality: 60, bufferToKeep: 30 },
      // Some live feeds suggest only two seconds while publishing their manifest every five seconds.
      // Stay far enough behind the edge to keep audio and video buffered between manifest updates.
      delay: { liveDelay: 15, useSuggestedPresentationDelay: false },
      text: { defaultEnabled: false },
      // A host that doesn't answer takes ten seconds a try. Once it plays, a live manifest is worth more of them.
      retryAttempts: { MPD: others ? 0 : 3 },
    },
  });
  const events = dashjs.MediaPlayer.events;
  player.on(events.ERROR, (e: { error?: { message?: string } | string }) => {
    const reason = typeof e.error === "string" ? e.error : (e.error?.message ?? "DASH error");
    if (stopsDash(e.error)) cb.onFatal(reason);
    else console.info(`DASH: ${reason} (playing on)`);
  });
  player.on(events.PLAYBACK_ERROR, () => cb.onFatal("DASH playback error"));
  player.on(events.STREAM_INITIALIZED, () =>
    player.updateSettings({ streaming: { retryAttempts: { MPD: 3 } } }),
  );
  for (const ev of [
    events.STREAM_INITIALIZED,
    events.TRACK_CHANGE_RENDERED,
    events.QUALITY_CHANGE_RENDERED,
  ])
    player.on(ev, () => cb.onTracks());
  player.initialize(
    video,
    new URL(stream.url, document.baseURI).href,
    autoplay,
    startAt > 0 ? startAt : undefined,
  );
  player.enableText(false);
  let chosen = -1;
  const roles = (t: { roles?: { value?: string }[] | null }) =>
    (t.roles ?? []).map((r) => (r.value ?? "").toLowerCase());
  const audio = () => player.getTracksFor("audio");
  const texts = () => player.getTracksFor("text");
  return {
    kind: "dash",
    audioTracks() {
      const current = player.getCurrentTrackFor("audio");
      return audio().map((t, i) => ({
        id: i,
        label: trackName(t.labels?.[0]?.text, t.lang, i + 1),
        selected: t === current || (!!current && t.id === current.id),
        lang: t.lang ?? undefined,
        main: roles(t).includes("main"),
        dub: roles(t).includes("dub"),
        auxiliary: roles(t).some((r) => r === "commentary" || r === "description"),
      }));
    },
    setAudio(id) {
      const t = audio()[id];
      if (t) player.setCurrentTrack(t);
    },
    levels: () =>
      player
        .getRepresentationsByType("video")
        .map((r, i) => ({ id: i, height: r.height, label: `${r.height}p` }))
        .sort((a, b) => b.height - a.height),
    level: () => chosen,
    setLevel(id) {
      chosen = id;
      player.updateSettings({
        streaming: { abr: { autoSwitchBitrate: { video: id < 0 } } },
      });
      if (id >= 0) player.setRepresentationForTypeByIndex("video", id, true);
      cb.onTracks();
    },
    details() {
      const video = player.getCurrentTrackFor("video");
      const sound = player.getCurrentTrackFor("audio");
      // HDR is told by the manifest's transfer characteristics: 16 is PQ, 18 is HLG.
      const properties = [
        ...((video?.essentialProperties ?? []) as DashProperty[]),
        ...((video?.supplementalProperties ?? []) as DashProperty[]),
      ];
      const transfer = properties.find((p) =>
        p.schemeIdUri?.endsWith(":TransferCharacteristics"),
      )?.value;
      return {
        range: streamRange(
          player.getCurrentRepresentationForType("video")?.codecs,
          transfer === "16" ? "PQ" : transfer === "18" ? "HLG" : null,
        ),
        lang: sound?.lang,
        // Dolby writes a bit mask here instead of a count, which is left out.
        channels: Number(sound?.audioChannelConfiguration?.[0]?.value),
        codec: sound?.codec,
      };
    },
    embeddedSubs: () =>
      texts().map((t, i) => ({
        id: i,
        label: trackName(t.labels?.[0]?.text, t.lang, i + 1, "Subtitle"),
        lang: t.lang ?? undefined,
        forced: roles(t).some((r) => r.includes("forced")),
      })),
    setEmbeddedSub(id) {
      player.enableText(id >= 0);
      if (id >= 0) player.setTextTrack(id);
    },
    destroy() {
      player.destroy();
    },
  };
}
