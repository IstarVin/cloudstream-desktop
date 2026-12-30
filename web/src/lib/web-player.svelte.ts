import type JASSUB from "jassub";
import { api, ApiError, episodeLabel, streamLinks } from "./api";
import { canConvert } from "./player/converted";
import {
  attach,
  attachConverted,
  convertedTracks,
  preload,
  type AudioTrack,
  type EmbeddedSub,
  type Engine,
  type Level,
} from "./player/engine";
import { normalizeLanguage, originalLanguage, pickAudio, pickEmbeddedSub } from "./player/audio";
import { type MediaDetails, mediaParts, probedDetails } from "./player/media";
import { redrawWith } from "./player/mkv-subs";
import { prefs } from "./player/prefs.svelte";
import {
  autoPickAudible,
  currentSkip,
  endedEarly,
  isWatched,
  LINK_TTL_MS,
  orderSubtitles,
  playsSilently,
  decodesAhead,
  PREFETCH_FRACTION,
  preferredLanguage,
  rankedLinks,
  SAME_SOURCE_WAIT_MS,
  sameSource,
  shouldRenewLinks,
  SUCCESS_AFTER_SECONDS,
} from "./player/rules";
import { srtToVtt } from "./player/srt-to-vtt";
import { DOWNLOADED_SOURCE } from "./ranking";
import {
  assLines,
  delayTo,
  tidyLines,
  trackLines,
  type SubtitleLine,
} from "./player/subtitle-lines";
import { awaitServer, SERVER_AWAY } from "./reconnect";
import { sources, type SourceList, type Target } from "./sources.svelte";
import type {
  ConvertInfo,
  Details,
  Episode,
  Link,
  ProgressRequest,
  Settings,
  SkipRange,
  Stream,
  Subtitle,
  SubtitleFormat,
} from "./types";

/** One title being played: its episodes (one dub for anime) and which one is current; movies have none. */
export interface Item {
  details: Details;
  episodes: Episode[];
  index: number;
  data: string;
}

function itemOf(details: Details, data: string): Item {
  const target = details.episodes.find((e) => e.data === data);
  if (!target || details.movieData === data) return { details, episodes: [], index: -1, data };
  const list = details.episodes.filter((e) => e.dub === target.dub);
  return { details, episodes: list, index: list.indexOf(target), data };
}

const itemAt = (item: Item, i: number): Item => ({
  ...item,
  index: i,
  data: item.episodes[i].data,
});
const episodeOf = (item: Item) => item.episodes[item.index] as Episode | undefined;

/** A side-loaded subtitle fetched for the browser: WebVTT as a blob URL, ASS as text for JASSUB. */
export interface LoadedSub {
  id: string;
  lang: string;
  format: SubtitleFormat;
  src?: string;
  text?: string;
}

/** A subtitle the viewer chose. A list that is loaded again has it under another id, but with the same label. */
interface ChosenSub {
  id: string;
  /** Its label, once the list with it is here. */
  lang?: string;
}

const MIME_FORMATS: Record<string, SubtitleFormat> = {
  "text/x-ssa": "ass",
  "text/vtt": "vtt",
  "application/x-subrip": "srt",
  "application/ttml+xml": "ttml",
};

/** Half-second ticks of playback before a file without decoded audio counts as silent. */
const SOUND_CHECK_TICKS = 3;

/** `HTMLMediaElement.HAVE_FUTURE_DATA`: there is enough to start playing. */
const HAVE_FUTURE_DATA = 3;

/** `HTMLMediaElement.NETWORK_IDLE`: the browser has stopped fetching. */
const NETWORK_IDLE = 1;

/** How long the source picker waits for a downloaded copy to be listed. */
const SAVED_WAIT_MS = 1000;
/** How long starting waits to hear where the episode was left. */
const RESUME_WAIT_MS = 5000;
/** A link the server doesn't know although its list is this new is a bad link, not a forgotten one. */
const FORGOTTEN_AFTER_MS = 5000;
/** Whether [error] says that the server doesn't know a link any more, from a list this old. */
const forgotten = (error: unknown, age: number) =>
  error instanceof ApiError && error.status === 410 && age > FORGOTTEN_AFTER_MS;
/**
 * Whether the server doesn't know a link any more, by its answer to a [request] about it. It was restarted then, which
 * ended every address it had given out.
 */
const hasForgotten = (request: Promise<unknown>, age: number) =>
  request.then(
    () => false,
    (error) => forgotten(error, age),
  );

type Status = "resolving" | "loading" | "playing" | "error" | "ended";

/** What to play. The title and label are shown until its details are in. */
export type PlayTarget = Pick<Target, "provider" | "url" | "data" | "details"> &
  Partial<Pick<Target, "title" | "label">>;

interface StartRequest {
  target: PlayTarget;
  at?: number;
  link?: Link;
  subs: string[];
  linkId?: string;
}

const sleep = (ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms));

/** How far [v] can play on from where it is without loading more. */
function bufferedEnd(v: HTMLVideoElement): number {
  const { buffered: b, currentTime: at } = v;
  for (let i = 0; i < b.length; i++) if (b.start(i) <= at + 0.5 && b.end(i) >= at) return b.end(i);
  return at;
}

/**
 * The player in this browser, a port of the phone app's `PlayerViewModel`: auto-picks the best link and falls back
 * to the next when one fails, adds subtitles, saves progress, skips openings and plays the next episode.
 */
class WebPlayer {
  open = $state(false);
  /** Shrunk to a floating window so the rest of the app can be used while it plays. */
  minimized = $state(false);
  /** A swipe-seek is under way: the video is held paused until the finger lifts. */
  scrubbing = $state(false);
  item = $state<Item | null>(null);
  /** What [start] was last asked for: shown until the item is there, and asked for again if it couldn't be loaded. */
  request = $state.raw<StartRequest | null>(null);
  status = $state<Status>("resolving");
  private said = $state<string | null>(null);
  /** The episode's links and subtitles. The sheet may be showing another episode's. */
  list = $state.raw<SourceList | null>(null);
  current = $state<Link | null>(null);
  failed = $state<string[]>([]);

  loadedSubs = $state<LoadedSub[]>([]);
  /** The side-loaded subtitle on screen, or null for an embedded one or none. */
  subtitle = $state<string | null>(null);
  /** Why the subtitle the viewer picked can't be shown. */
  subtitleError = $state<string | null>(null);
  embeddedSub = $state(-1);
  /** The embedded subtitle's cues, when the screen draws them (MKV text tracks). */
  embeddedTrack = $state.raw<TextTrack | null>(null);
  subtitlesOff = $state(false);
  /** The text track on screen, whoever draws it; null for ASS or none. Set by the screen, which has the elements. */
  textTrack = $state.raw<TextTrack | null>(null);
  /** The delays set for this episode's subtitles in ms, by [delayKey]. Each has its own, as each can be timed to another cut. */
  private delays = $state<Record<string, number>>({});
  /** The subtitle on screen among [delays]; null without one, or with one that can't be moved (dash.js times its own). */
  private readonly delayKey = $derived.by(() => {
    if (this.subtitle != null) return this.subtitle;
    if (this.embeddedSub < 0 || !this.movesEmbedded) return null;
    return `in stream: ${this.embeddedSubs.find((s) => s.id === this.embeddedSub)?.label}`;
  });
  private movesEmbedded = $state(false);
  readonly canSync = $derived(this.delayKey != null);
  /** How much later the subtitle on screen is shown than its file says, in ms; negative for earlier. */
  readonly subtitleDelay = $derived(this.delayKey == null ? 0 : (this.delays[this.delayKey] ?? 0));

  audioTracks = $state<AudioTrack[]>([]);
  levels = $state<Level[]>([]);
  level = $state(-1);
  embeddedSubs = $state<EmbeddedSub[]>([]);
  /** The picture's range and the sound's language, speakers and codec, as far as they're known. */
  media = $state<string[]>([]);
  /** The same, of a plain file, which only the server can tell. */
  private fileDetails: MediaDetails | null = null;
  private described = false;
  private probe: { url: string; info: Promise<ConvertInfo> } | null = null;

  private reached = $state(0);
  duration = $state(0);
  buffered = $state(0);
  paused = $state(true);
  buffering = $state(false);
  /** Whether this episode has had a picture yet; until then the loading screen stands in for it. */
  pictured = $state(false);
  rate = $state(1);
  /** A held speed that was locked on: the speed to go back to, or null without a lock. */
  speedLock = $state<number | null>(null);
  /** The speed to go back to once a held one is let go. */
  private heldFrom: number | null = null;

  skips = $state<SkipRange[]>([]);
  /** The opening/ending the position is in, while the player offers to skip it. */
  skip = $state<SkipRange | null>(null);
  /** Seconds until the next episode starts, while the end card counts down. */
  upNext = $state<number | null>(null);
  /** Asks the screen to open the source picker (auto-play is off, or every link failed). */
  pickSource = $state(false);
  /** The link plays without sound because this browser can't decode its audio, and no other link was better. */
  noSound = $state(false);

  video: HTMLVideoElement | null = null;
  private engine: Engine | null = null;
  private jassub: JASSUB | null = null;
  private settings: Settings | null = null;
  private tried = new Set<string>();
  /** When the list that the current link is from was asked for; the sheet may have had it loaded again since. */
  private listedAt = 0;
  private chosenSubs: ChosenSub[] = [];
  /** Subtitles being fetched, by id. */
  private subLoads = new Map<string, Promise<LoadedSub>>();
  /** Counts the viewer's subtitle choices, so one that is slow to load doesn't undo a later one. */
  private subChoice = 0;
  /** The same for the sources picked. */
  private linkChoice = 0;
  private skipped = new Set<SkipRange>();
  /** Where the next link starts; null until it is known. */
  private startAt: number | null = null;
  /** Settles once it is known where the episode was left. */
  private resumed: Promise<void> | null = null;
  /** The next link starts paused, because the viewer had paused the last one. */
  private stayPaused = false;
  private playStartedAt: number | null = null;
  private recordedSuccess = false;
  /** Ticks the current link has played, until its sound has been checked; null once it has. */
  private soundTicks: number | null = 0;
  /** A file that isn't played until it's known whether it has sound here. */
  private holding = false;
  /** The current link was chosen by auto-play, so it may be swapped for one with sound. */
  private autoPicked = false;
  /** What the current link's file plays from, for having the server convert its audio. */
  private stream: Stream | null = null;
  /** Links the server couldn't convert the audio of. */
  private unconvertible = new Set<string>();
  /** The name of the embedded subtitle that was on screen, to show again if the next stream has it. */
  private keepSub: string | null = null;
  /** Links of this episode found to be silent here, best first. */
  private silentLinks: Link[] = [];
  /** Sources that had a silent link, remembered for the title's other episodes. */
  private silentSources = new Set<string>();
  /** Whether an MKV's own subtitle has been considered for showing, for the current link. */
  private embeddedPicked = false;
  /** Whether the audio track has been chosen for the current link. */
  private audioPicked = false;
  /** The title [audioChosen] and [silentSources] are about. */
  private title = "";
  /** The language the viewer picked by hand for this title; it follows them to the next episode and link. */
  private audioChosen: string | null = null;
  /** The side-loaded subtitle on screen was picked by the player, not the viewer. */
  private subtitleAuto = false;
  private skipsRequested = false;
  private lastSaved = 0;
  /** Counts the episodes opened. Work under way for an earlier one is dropped. */
  private session = 0;
  /** Counts the times a stream was let go of or replaced; one still loading for an earlier count isn't wanted. */
  private loads = 0;
  /** The [loads] count of the stream whose failure is being dealt with. */
  private failing = -1;
  private pickTimer: ReturnType<typeof setInterval> | undefined;
  private tickTimer: ReturnType<typeof setInterval> | undefined;
  /** When [position] was noted. */
  private notedAt = 0;
  private countdown: ReturnType<typeof setInterval> | undefined;
  private prefetch: (() => void) | undefined;
  /** When the next episode's links were last asked for ahead of time. */
  private prefetchedAt = 0;
  private videoWaiters: ((v: HTMLVideoElement) => void)[] = [];
  private resumeAfterScrub = false;
  /** Called once a forced save (pause, close, end) has reached the server, so screens can refetch progress. */
  onProgressSaved: (() => void) | null = null;

  /** Where the video was when it was last looked at, or where it is to start. */
  get position(): number {
    return this.reached;
  }

  set position(at: number) {
    this.reached = at;
    this.notedAt = Date.now();
  }

  /** What the screen says while nothing plays, or why something doesn't. */
  get message(): string | null {
    return this.status === "resolving" && this.list?.away ? SERVER_AWAY : this.said;
  }

  set message(text: string | null) {
    this.said = text;
  }

  get profile() {
    const s = this.settings;
    return s?.source_profiles.find((p) => p.id === s.source_profile);
  }

  get episode() {
    return this.item ? episodeOf(this.item) : undefined;
  }

  get label() {
    const item = this.item;
    const ep = item && episodeOf(item);
    return item && ep ? episodeLabel(ep, item.index) : null;
  }

  get hasNext() {
    return !!this.item && this.item.index >= 0 && this.item.index + 1 < this.item.episodes.length;
  }

  get hasPrev() {
    return !!this.item && this.item.index > 0;
  }

  /** Whether this episode is the one playing here (for the sources sheet). */
  playing(provider: string, data: string) {
    return this.open && this.item?.details.provider === provider && this.item.data === data;
  }

  private ranked() {
    return rankedLinks(
      this.list?.links ?? [],
      this.profile,
      new Set(this.failed),
      this.current?.id,
    );
  }

  // ---- the <video> -------------------------------------------------------------------------------------------

  bind(video: HTMLVideoElement) {
    this.video = video;
    video.volume = prefs.value.volume;
    video.muted = prefs.value.muted;
    this.rate = video.playbackRate;
    this.speedLock = null;
    this.heldFrom = null;
    for (const w of this.videoWaiters.splice(0)) w(video);
  }

  unbind() {
    this.video = null;
  }

  private waitVideo(): Promise<HTMLVideoElement> {
    return this.video
      ? Promise.resolve(this.video)
      : new Promise((resolve) => this.videoWaiters.push(resolve));
  }

  /** Events from the `<video>` the screen forwards. */
  onVideoEvent(type: string) {
    const v = this.video;
    if (!v) return;
    switch (type) {
      case "playing":
        this.buffering = false;
        if (this.status === "loading") {
          this.status = "playing";
          this.message = null;
        }
        if (this.status === "playing") this.pictured = true;
        void this.describeFile();
        break;
      case "loadeddata":
        // Not one that arrives late, after its stream was let go of. One held back may yet make way for its conversion.
        if (this.status === "loading" && !this.holding) this.pictured = true;
        break;
      case "canplay":
        this.settleSound();
        break;
      case "waiting":
        this.buffering = true;
        break;
      case "pause":
        // A swipe-seek holds the video still, and an error or the end stops it. None of that is the viewer pausing.
        if (this.scrubbing || v.error || v.ended) break;
        this.paused = true;
        this.saveProgress(true);
        break;
      case "play":
        this.paused = false;
        this.leaveEnd();
        break;
      case "seeking":
        // The browser has controls of its own (its floating window's, or an iPhone's in fullscreen).
        if (this.status === "playing") this.position = v.currentTime;
        break;
      case "ended":
        this.onEnded();
        break;
      case "ratechange":
        this.rate = v.playbackRate;
        break;
      case "volumechange":
        prefs.update({ volume: v.volume, muted: v.muted });
        break;
    }
  }

  // ---- starting --------------------------------------------------------------------------------------------

  /**
   * Opens the player on [data] of a title and starts it. [linkId] is a link known only by id (cast from another
   * device), played once it streams in.
   */
  async start(target: PlayTarget, at?: number, link?: Link, subs: string[] = [], linkId?: string) {
    if (
      at == null &&
      !link &&
      !linkId &&
      !subs.length &&
      this.playing(target.provider, target.data) &&
      this.status === "playing" &&
      !this.buffering
    ) {
      // On already, probably in the small window: carry on instead of loading it again.
      this.minimized = false;
      if (this.paused) this.toggle();
      return;
    }
    // What was playing stops here, not only once the new title has loaded.
    this.saveProgress(true);
    this.reset();
    const session = this.session;
    this.request = { target, at, link, subs, linkId };
    this.item = null;
    this.open = true;
    this.minimized = false;
    this.status = "resolving";
    this.message = "Loading…";
    // Most links need this player, and finding links takes the longest: neither waits for the details.
    preload("M3U8");
    this.listSources(
      { ...target, title: target.title ?? target.details?.name ?? "", label: target.label ?? null },
      !!link,
    );
    try {
      const [details, settings] = await Promise.all([
        target.details ?? api.details(target.provider, target.url, undefined, target.data),
        api.settings(),
      ]);
      if (session !== this.session) return;
      this.settings = settings;
      this.openItem(itemOf(details, target.data), at ?? null, { link, subs, linkId });
    } catch (e) {
      if (session !== this.session) return;
      this.status = "error";
      this.message = e instanceof Error ? e.message : String(e);
    }
  }

  private openItem(
    item: Item,
    at: number | null,
    opts: {
      link?: Link;
      linkId?: string;
      subs?: string[];
    } = {},
  ) {
    this.saveProgress(true);
    this.reset();
    const d = item.details;
    const title = `${d.provider}\n${d.url}`;
    if (title !== this.title) {
      this.title = title;
      this.audioChosen = null;
      this.silentSources.clear();
    }
    this.item = item;
    void this.complete(item);
    this.startAt = at;
    this.position = at ?? 0;
    this.status = "resolving";
    this.message = "Finding links…";
    const target: Target = {
      provider: d.provider,
      url: d.url,
      data: item.data,
      title: d.name,
      label: this.label,
      details: d,
    };
    if (!this.list?.isFor(target)) this.listSources(target);
    // It has been loading since before the title was known.
    else if (sources.list === this.list) sources.target = target;
    this.addChosenSubs(opts.subs ?? []);
    void this.findStart(item);
    this.tickTimer = setInterval(() => this.tick(), 500);
    this.updateMediaSession();
    const { link, linkId } = opts;
    if (link) void this.play(link);
    else if (linkId) {
      const list = this.list;
      // Another device may have picked it from a newer list than the one here.
      if (list?.done && !list.links.some((l) => l.id === linkId)) list.load();
      this.playWhenListed((l) => l.id === linkId);
    } else this.choose();
  }

  /**
   * Has the source asked about a title that started from its download alone, for the rest of its episodes and what skip
   * times need. Playback doesn't wait, and goes on as it is when the source can't be asked.
   */
  private async complete({ details }: Item) {
    if (!details.partial) return;
    const session = this.session;
    const { provider, url } = details;
    const found = await api.details(provider, url).catch(() => null);
    const now = this.item;
    if (!found || !now || session !== this.session) return;
    // It stays the title the download names, or history and progress would be kept twice.
    const item = itemOf({ ...found, provider, url }, now.data);
    if (now.index >= 0 && item.index < 0) return;
    this.item = item;
    this.prefetchedAt = 0;
    // Looked for without the title's ids, which found nothing.
    if (!this.skips.length) this.skipsRequested = false;
    this.updateMediaSession();
  }

  /** Lets auto-play choose a link, or the viewer when it's off. */
  private choose() {
    if (this.settings?.autoplay_best ?? true) this.autoPick(false);
    else this.offerSources();
  }

  /**
   * Asks the viewer to pick, except that a downloaded copy plays by itself. The server names that one at once, so the
   * picker waits a moment for the first link.
   */
  private offerSources() {
    clearInterval(this.pickTimer);
    this.message = "Choose a source";
    const list = this.list;
    const since = Date.now();
    const run = () => {
      const saved = list?.links.find((l) => l.source === DOWNLOADED_SOURCE && l.playable);
      if (saved) return void this.play(saved);
      if (!list?.links.length && !list?.done && Date.now() - since < SAVED_WAIT_MS) return;
      clearInterval(this.pickTimer);
      this.pickSource = true;
    };
    this.pickTimer = setInterval(run, 100);
    run();
  }

  /** Has the episode's links looked up. A list from a while ago will do if a link from it was [picked]. */
  private listSources(target: Target, picked = false) {
    const before = this.list;
    this.list = sources.listFor(target);
    if (!picked && Date.now() - this.list.loadedAt > LINK_TTL_MS) this.list.load();
    // The sheet goes along if it was showing what played here.
    if (before && before !== this.list && sources.list === before) sources.load(target);
    sources.release(before);
  }

  /** Looks up where the episode was left. The first link waits for that, but not for long. */
  private async loadResume(item: Item) {
    const session = this.session;
    const ask = () => api.resume(item.details.provider, item.data);
    const left = await Promise.race([
      ask()
        .catch(ask)
        .catch(() => null),
      sleep(RESUME_WAIT_MS),
    ]);
    if (session !== this.session) return;
    if (left) this.startAt ??= left.position ?? null;
    // The server may have been away: the next link that is to play asks again.
    else this.resumed = null;
  }

  /** Has [startAt] say where the episode was left, unless it is known already where to start. */
  private async findStart(item: Item) {
    // A live stream starts where it is now, not where it was left.
    if (this.startAt == null && item.details.kind !== "live")
      await (this.resumed ??= this.loadResume(item));
  }

  /** Stops the current stream and timers and forgets the episode, except for the item itself. */
  private reset() {
    this.session++;
    clearInterval(this.tickTimer);
    this.cancelUpNext();
    this.prefetch?.();
    this.prefetch = undefined;
    this.prefetchedAt = 0;
    this.forgetLinks();
    this.listedAt = 0;
    this.startAt = null;
    this.resumed = null;
    this.stayPaused = false;
    this.autoPicked = false;
    this.keepSub = null;
    this.skipped.clear();
    this.skipsRequested = false;
    this.skips = [];
    this.skip = null;
    for (const s of this.loadedSubs) if (s.src) URL.revokeObjectURL(s.src);
    this.loadedSubs = [];
    this.subLoads = new Map();
    this.chosenSubs = [];
    this.subtitle = null;
    this.subtitleError = null;
    this.subtitlesOff = false;
    this.delays = {};
    this.position = 0;
    this.duration = 0;
    this.buffered = 0;
    this.pictured = false;
  }

  /** Lets go of the current link and of what is known about the others. */
  private forgetLinks() {
    clearInterval(this.pickTimer);
    this.detach();
    this.current = null;
    this.failed = [];
    this.tried.clear();
    this.silentLinks = [];
    this.unconvertible.clear();
    this.probe = null;
    this.noSound = false;
    this.pickSource = false;
  }

  private detach() {
    this.loads++;
    const shown = this.embeddedSubs.find((s) => s.id === this.embeddedSub);
    if (shown) this.keepSub = shown.label;
    this.engine?.destroy();
    this.engine = null;
    this.holding = false;
    this.dropJassub();
    this.audioTracks = [];
    this.levels = [];
    this.level = -1;
    this.embeddedSubs = [];
    this.embeddedSub = -1;
    this.embeddedTrack = null;
    this.media = [];
    this.fileDetails = null;
    this.described = false;
    this.buffering = false;
  }

  private autoPick(fallback: boolean) {
    clearInterval(this.pickTimer);
    const run = () => {
      const list = this.list;
      if (!list) return;
      const pick = autoPickAudible(
        list.links,
        this.profile,
        new Set(this.failed),
        this.tried,
        list.done,
        fallback,
        { sources: this.silentSources, links: this.silentLinks.length },
      );
      if (pick === null) return;
      clearInterval(this.pickTimer);
      // Every other link failed or was silent too: the best silent one still beats no video.
      const link =
        pick === "none" ? this.silentLinks.find((l) => !this.failed.includes(l.id)) : pick;
      if (link) {
        void this.play(link, pick !== "none");
        return;
      }
      this.status = "error";
      this.pickSource = true;
      if (this.tried.size) this.message = "All links failed";
      else if (!list.links.some((l) => l.playable))
        this.message = (!list.links.length && list.error) || "No playable links";
      else this.message = "No playable links match this source profile. Pick one yourself.";
    };
    this.pickTimer = setInterval(run, 250);
    run();
  }

  /**
   * Plays the link that [match]es once it's among the episode's links. If it doesn't turn up, all links being there or
   * the server having looked for [wait] ms, this picks as usual.
   */
  private playWhenListed(match: (l: Link) => boolean, wait = Infinity) {
    clearInterval(this.pickTimer);
    const list = this.list;
    if (!list) return;
    const run = () => {
      const link = list.links.find(match);
      if (link) void this.play(link, this.autoPicked);
      else if (list.done || (!list.away && Date.now() - list.loadedAt >= wait))
        this.autoPick(false);
    };
    this.pickTimer = setInterval(run, 250);
    run();
  }

  /**
   * Plays [link] from [startAt], or from where the episode was left. [auto] when auto-play chose it, so it may move on
   * to another link if this one has no sound here.
   */
  private async play(link: Link, auto = false) {
    clearInterval(this.pickTimer);
    if (!this.item) return;
    this.detach();
    const load = this.loads;
    const wanted = () => load === this.loads;
    if (!this.listedAt || this.list?.links.some((l) => l.id === link.id))
      this.listedAt = this.list?.loadedAt ?? 0;
    this.tried.add(link.id);
    // Picked again after it failed, it gets another chance.
    this.failed = this.failed.filter((id) => id !== link.id);
    this.playStartedAt = null;
    // One that played well before stays worth looking up again.
    this.recordedSuccess &&= this.current?.id === link.id;
    this.embeddedPicked = false;
    this.audioPicked = false;
    this.soundTicks = 0;
    this.autoPicked = auto;
    this.noSound = false;
    this.stream = null;
    this.current = link;
    this.status = "loading";
    this.message = `Loading ${link.source} ${link.qualityLabel}…`;
    this.paused = this.stayPaused;
    this.pickSource = false;
    this.cancelUpNext();
    preload(link.type);
    try {
      const [stream, video] = await Promise.all([
        api.stream(link.id),
        this.waitVideo(),
        this.findStart(this.item),
      ]);
      if (!wanted()) return;
      this.stream = stream;
      const at = (this.startAt ??= 0);
      this.position = at;
      const engine = await attach(
        video,
        stream,
        at,
        {
          onFatal: (reason) => {
            if (wanted()) void this.onLinkFailed(reason);
          },
          onTracks: () => {
            if (wanted()) this.syncTracks();
          },
        },
        { wanted, autoplay: !this.stayPaused, others: this.othersLeft() },
      );
      if (!engine) return;
      if (!wanted()) return engine.destroy();
      this.engine = engine;
      this.movesEmbedded = engine.kind !== "dash";
      this.syncTracks();
      // dash.js starts playback once its stream is initialized. Calling play here emits the play event before
      // its manifest updater is listening, so a live feed never refreshes and stops after its initial segments.
      // A plain file starts from [settleSound] where the browser can tell that early that it'd be silent.
      this.holding = engine.kind === "native" && decodesAhead(navigator.userAgent);
      if (engine.kind !== "dash" && !this.holding && !this.stayPaused) this.playVideo(video);
      void this.applyDefaultSubtitles(link);
    } catch (e) {
      if (!wanted()) return;
      // The server forgot these links (they expire); resolve again from where we were.
      if (forgotten(e, Date.now() - this.listedAt)) this.renew(link);
      else void this.onLinkFailed(e instanceof Error ? e.message : String(e));
    }
  }

  private playVideo(video: HTMLVideoElement) {
    const load = this.loads;
    video.play().catch(() => {
      // Autoplay with sound can be blocked until the user interacts; they press play. A link that can't play isn't that.
      if (load === this.loads && !video.error) this.paused = true;
    });
  }

  /** Whether the current stream is still waiting for [settleSound]. */
  private get held() {
    return this.holding && this.status === "loading";
  }

  /**
   * Whether the viewer has [v] paused. Browsers also pause it on an error, and where a file breaks off, after which the
   * next link is to play.
   */
  private isPaused(v: HTMLVideoElement) {
    return v.error || v.ended ? this.paused : v.paused;
  }

  /** What the next stream has to know about this one: how far it got, and whether the viewer had paused it. */
  private noteState() {
    const v = this.video;
    // A live stream has no place to go back to.
    if (this.status === "playing" && this.item?.details.kind !== "live")
      this.startAt = this.position;
    // dash.js only starts the video once it has loaded, and neither does a held one say anything by being paused.
    if (
      v &&
      this.engine &&
      !this.held &&
      !(this.status === "loading" && this.engine.kind === "dash")
    )
      this.stayPaused = this.scrubbing ? !this.resumeAfterScrub : this.isPaused(v);
  }

  /** Whether there is, or may still come, another link to go on with. */
  private othersLeft() {
    return !this.list?.done || this.ranked().some((l) => !this.tried.has(l.id));
  }

  /** The current link can't play, or stopped playing: tries the next one, or looks the links up again. */
  private async onLinkFailed(reason: string) {
    const failed = this.current;
    const load = this.loads;
    // The end has been reached, or this failure is being dealt with already.
    if (!failed || !this.list || this.status === "ended" || this.failing === load) return;
    this.failing = load;
    if (!(await this.serverReached(load))) return;
    const age = Date.now() - this.listedAt;
    const expired =
      this.hasExpired(age) || (await hasForgotten(api.reportLink(failed.id, false), age));
    if (load !== this.loads) return;
    this.noteState();
    if (expired) {
      console.info(`Link ${failed.source} failed (${reason}); its address may have expired`);
      this.renew(failed);
      return;
    }
    this.failed = [...this.failed, failed.id];
    this.detach();
    const next = this.ranked().find((l) => !this.tried.has(l.id));
    console.info(`Link ${failed.source} failed (${reason}); next: ${next?.source}`);
    this.status = "resolving";
    this.message = next
      ? `Link failed, trying ${next.source} ${next.qualityLabel}…`
      : "Link failed, waiting for more links…";
    this.autoPick(true);
  }

  /** Whether the current link, from a list this old, is one to look up again rather than to give up on. */
  private hasExpired(age: number) {
    return shouldRenewLinks(age, this.recordedSuccess || !this.autoPicked, this.othersLeft());
  }

  /**
   * Whether the server answers. If it doesn't, no link can play and this one isn't to blame: it is played again once
   * the server is back, and until then what has been buffered plays on.
   */
  private async serverReached(load: number): Promise<boolean> {
    const server = await awaitServer(
      () => load === this.loads,
      () => (this.message = SERVER_AWAY),
    );
    if (server !== "back") return server === "there";
    this.noteState();
    if (this.current) void this.play(this.current, this.autoPicked);
    return false;
  }

  /**
   * Has the episode's links looked up again and plays on from the same point: from [like]'s source if it is still
   * there, as only its address will have expired.
   */
  private renew(like: Link | null) {
    this.forgetLinks();
    this.cancelUpNext();
    this.status = "resolving";
    this.message = like ? "The link expired, getting a new one…" : "Finding links…";
    const list = this.list;
    // The sheet may have had them looked up again already, which gives them other ids.
    const renewed =
      like &&
      list?.done &&
      Date.now() - list.loadedAt <= LINK_TTL_MS &&
      list.links.some((l) => l.playable) &&
      !list.links.some((l) => l.id === like.id);
    if (!renewed) list?.load(true);
    if (like) this.playWhenListed((l) => l.playable && sameSource(l, like), SAME_SOURCE_WAIT_MS);
    else this.choose();
  }

  /**
   * hls.js and dash.js report audio they can't play, but a plain file with only Dolby or DTS tracks just plays without
   * sound. The server converts the audio then; if it can't, there's [giveUpOnSound].
   */
  private checkSound(v: HTMLVideoElement) {
    if (this.soundTicks == null || this.engine?.kind !== "native") return;
    if (++this.soundTicks >= SOUND_CHECK_TICKS) this.judgeSound(v);
  }

  /** Sees to it if none of the file's sound has been decoded; false if there's nothing to do. */
  private judgeSound(v: HTMLVideoElement): boolean {
    this.soundTicks = null;
    const link = this.current;
    if (!link || !playsSilently(v as Parameters<typeof playsSilently>[0])) return false;
    if (canConvert() && this.stream?.proxied && !this.unconvertible.has(link.id))
      void this.convertSound(link, this.stream);
    else this.giveUpOnSound(link);
    return true;
  }

  /** Plays a held file once enough of it is there to tell that it has sound, so a silent one is never seen running. */
  private settleSound() {
    const v = this.video;
    if (!v || !this.held || this.soundTicks == null || v.error || v.seeking) return;
    if (v.readyState >= HAVE_FUTURE_DATA) {
      // The counts can trail `canplay`: sound that's there is believed at once, its absence after a few more looks.
      const counts = v as Parameters<typeof playsSilently>[0];
      if (!counts.webkitAudioDecodedByteCount && ++this.soundTicks < SOUND_CHECK_TICKS) return;
      // Nothing counted at all says nothing yet, so [checkSound] looks again while it plays.
      if (!counts.webkitVideoDecodedByteCount) this.soundTicks = 0;
      else if (this.judgeSound(v)) return;
    } else if (v.networkState !== NETWORK_IDLE) return;
    // A browser saving data fetches no more until it's played; [checkSound] looks again then.
    this.release();
  }

  /** Lets a held file play. */
  private release() {
    const v = this.video;
    this.holding = false;
    if (!v) return;
    this.pictured ||= v.readyState >= HAVE_FUTURE_DATA;
    if (!this.stayPaused) this.playVideo(v);
  }

  /** What the server reads in the file at [url], asked once however many want to know. */
  private fileInfo(url: string): Promise<ConvertInfo> {
    if (this.probe?.url === url) return this.probe.info;
    const info = api.convertInfo(url);
    const probe = { url, info };
    this.probe = probe;
    // Asked again after a failure, which may have been the server's.
    info.catch(() => {
      if (this.probe === probe) this.probe = null;
    });
    return info;
  }

  /** Asks about a plain file once it plays. Without ffmpeg, or for a downloaded file, there is just nothing to show. */
  private async describeFile() {
    const url = this.stream?.proxied ? this.stream.url : null;
    if (this.described || !url || this.engine?.kind !== "native") return;
    this.described = true;
    const load = this.loads;
    try {
      const info = await this.fileInfo(url);
      if (load !== this.loads) return;
      this.fileDetails = probedDetails(info);
      this.syncTracks();
    } catch {
      // Playback doesn't depend on it.
    }
  }

  /** Swaps the silent file for the same one with its audio converted to AAC by the server, from the current position. */
  private async convertSound(link: Link, stream: Stream) {
    const silent = this.engine;
    let info;
    try {
      info = await this.fileInfo(stream.url);
    } catch (e) {
      if (this.engine === silent)
        void this.convertFailed(link, e instanceof Error ? e.message : String(e));
      return;
    }
    const video = this.video;
    if (this.engine !== silent || !video) return;
    // A file without any audio is meant to be silent.
    if (!info.audio.length) {
      if (this.held) this.release();
      return;
    }
    this.noteState();
    const at = video.currentTime;
    const tracks = convertedTracks(info, -1);
    const audio =
      this.preferredAudio(tracks) ?? tracks.find((t) => t.default)?.id ?? info.audio[0].index;
    this.detach();
    this.embeddedPicked = false;
    this.audioPicked = true;
    this.playStartedAt = null;
    this.startAt = at;
    this.position = at;
    this.status = "loading";
    this.message = "Converting the sound for this browser…";
    const load = this.loads;
    const engine = attachConverted(video, stream, info, at, audio, {
      onFatal: (reason) => {
        if (load === this.loads) void this.convertFailed(link, reason);
      },
      onTracks: () => this.syncTracks(),
    });
    this.engine = engine;
    this.movesEmbedded = true;
    this.syncTracks();
    if (this.subtitle) void this.showSubtitle(this.subtitle);
    if (!this.stayPaused) this.playVideo(video);
  }

  /**
   * The converted sound of [link] didn't come, or stopped. That's no fault of the file's when the server was away, or its
   * address has expired: then the link starts over.
   */
  private async convertFailed(link: Link, reason: string) {
    const load = this.loads;
    if (!(await this.serverReached(load))) return;
    const age = Date.now() - this.listedAt;
    const expired = this.hasExpired(age) || (await hasForgotten(api.stream(link.id), age));
    if (load !== this.loads) return;
    if (expired) {
      this.noteState();
      this.renew(link);
      return;
    }
    console.info(`Link ${link.source}: the server couldn't convert its audio (${reason})`);
    this.unconvertible.add(link.id);
    this.giveUpOnSound(link);
  }

  /**
   * Auto-play moves on to the next link; one the viewer picked plays on without sound, with a notice. The source's
   * record is left alone, since the same link works in mpv and may on the phone.
   */
  private giveUpOnSound(link: Link) {
    this.noteState();
    if (this.engine?.kind === "converted" && !this.autoPicked) {
      void this.play(link);
      return;
    }
    this.recordedSuccess = true;
    this.silentSources.add(link.source);
    if (!this.silentLinks.some((l) => l.id === link.id)) this.silentLinks.push(link);
    if (!this.autoPicked) {
      this.noSound = true;
      if (this.held) this.release();
      return;
    }
    console.info(`Link ${link.source} has no audio this browser can play; looking for another`);
    this.detach();
    this.status = "resolving";
    this.message = "No sound from this source, trying another…";
    this.autoPick(true);
  }

  dismissNoSound() {
    this.noSound = false;
  }

  private syncTracks() {
    const e = this.engine;
    if (!e) return;
    this.audioTracks = e.audioTracks();
    this.levels = e.levels();
    this.level = e.level();
    this.embeddedSubs = e.embeddedSubs();
    const details = e.details?.() ?? this.fileDetails;
    this.media = details ? mediaParts(details) : [];
    if (this.audioTracks.length > 1 && !this.audioPicked) {
      this.audioPicked = true;
      this.pickAudio();
    }
    if (this.embeddedSubs.length && !this.embeddedPicked) {
      this.embeddedPicked = true;
      this.pickEmbedded();
    }
  }

  /**
   * The audio in the title's original language (Japanese for anime, Chinese rather than a Hindi dub), or English when
   * the viewer picked the dubbed version of an episode; a language chosen by hand earlier wins.
   */
  private preferredAudio(tracks: AudioTrack[]): number | undefined {
    const d = this.item?.details;
    if (!d) return undefined;
    const i = pickAudio(tracks, {
      original: originalLanguage(d.type, d.tags),
      type: d.type,
      dubbed: this.episode?.dub === "Dubbed",
      chosen: this.audioChosen,
    });
    return i == null ? undefined : tracks[i]?.id;
  }

  private pickAudio() {
    const id = this.preferredAudio(this.audioTracks);
    const track = this.audioTracks.find((t) => t.id === id);
    if (!track || track.selected) return;
    this.engine?.setAudio(track.id);
    this.syncTracks();
  }

  /**
   * The stream's own subtitles (an MKV's, or HLS/DASH renditions) are timed to that very file, so an English one is
   * shown unless the viewer already chose something: a full track, or for a dub only a forced (signs and songs) one.
   * It also replaces a side-loaded subtitle the player picked by itself. One that was on screen when the stream was
   * swapped for another goes first.
   */
  private pickEmbedded() {
    if ((this.subtitle != null && !this.subtitleAuto) || this.subtitlesOff || this.embeddedSub >= 0)
      return;
    const keep = this.embeddedSubs.find((s) => s.label === this.keepSub);
    if (keep) return this.showEmbedded(keep.id);
    if (this.chosenSubs.length) return;
    const i = pickEmbeddedSub(this.embeddedSubs, this.episode?.dub === "Dubbed");
    const pick = i == null ? undefined : this.embeddedSubs[i];
    if (pick) this.showEmbedded(pick.id);
  }

  setAudio(id: number) {
    const track = this.audioTracks.find((t) => t.id === id);
    if (track) this.audioChosen = normalizeLanguage(track.lang, track.label) ?? this.audioChosen;
    this.audioPicked = true;
    this.engine?.setAudio(id);
    this.syncTracks();
  }

  setLevel(id: number) {
    this.engine?.setLevel(id);
  }

  // ---- subtitles -------------------------------------------------------------------------------------------

  /** Chosen ones, plus up to three in the preferred language; the first of those is shown unless it's a dub. */
  private async applyDefaultSubtitles(link: Link) {
    const subs = this.list?.subtitles ?? [];
    const chosen = this.chosenIn(subs);
    const auto = orderSubtitles(
      subs.filter((s) => !chosen.includes(s) && preferredLanguage(s.lang)),
      link,
      this.list?.done ?? false,
    ).slice(0, 3);
    // All of them now, so that changing to another one later is immediate.
    for (const s of [...chosen, ...auto]) this.loadSub(s).catch(() => {});
    const load = this.loads;
    if (this.subtitle) await this.showSubtitle(this.subtitle);
    // Another link, or episode, looks after its own.
    if (load === this.loads && this.givesWay(chosen))
      await this.showFirst(this.episode?.dub === "Dubbed" ? chosen : [...chosen, ...auto]);
  }

  /** Whether the subtitle on screen, if there is one, gives way to one of the [chosen]: the player picked it by itself. */
  private givesWay(chosen: Subtitle[]) {
    return !this.subtitle || (this.subtitleAuto && chosen.length > 0);
  }

  /** Subtitles arriving after the link started: add a chosen one, or the first preferred one if none is on yet. */
  onSubtitleArrived() {
    this.adoptSubtitles();
    const link = this.current;
    const list = this.list;
    if (!link || !list || !this.engine) return;
    const chosen = this.chosenIn(list.subtitles);
    if (!this.givesWay(chosen)) return;
    const preferred = list.subtitles.filter((s) => preferredLanguage(s.lang));
    const auto =
      this.episode?.dub === "Dubbed" ? [] : orderSubtitles(preferred, link, list.done).slice(0, 3);
    void this.showFirst(chosen.length ? chosen : auto);
  }

  /** The chosen ones among [subs], the latest choice first. */
  private chosenIn(subs: Subtitle[]): Subtitle[] {
    const place = (s: Subtitle) => this.chosenSubs.findIndex((c) => c.id === s.id);
    return subs.filter((s) => place(s) >= 0).sort((a, b) => place(b) - place(a));
  }

  private isChosen(id: string) {
    return this.chosenSubs.some((c) => c.id === id);
  }

  /** Shows the first of [subs] that loads, unless something else is on, or subtitles are off. */
  private async showFirst(subs: Subtitle[]) {
    if (this.subtitlesOff || this.embeddedSub >= 0) return;
    for (const s of subs) if (await this.selectSubtitle(s, false)) return;
  }

  /** A list that was loaded again has new ids for the same subtitles: those here or chosen go by them from now on. */
  private adoptSubtitles() {
    const subs = this.list?.subtitles ?? [];
    for (const had of this.loadedSubs) {
      if (subs.some((s) => s.id === had.id)) continue;
      const now = subs.find(
        (s) => s.lang === had.lang && !this.loadedSubs.some((l) => l.id === s.id),
      );
      if (!now) continue;
      const before = had.id;
      had.id = now.id;
      if (this.subtitle === before) this.subtitle = now.id;
      if (this.delays[before]) this.delays[now.id] = this.delays[before];
      for (const c of this.chosenSubs) if (c.id === before) c.id = now.id;
    }
    for (const c of this.chosenSubs) {
      const now =
        subs.find((s) => s.id === c.id) ??
        subs.find((s) => s.lang === c.lang && !this.isChosen(s.id));
      if (now) Object.assign(c, { id: now.id, lang: now.lang });
    }
  }

  /** Downloads a subtitle once; the server sniffs the format and serves it with the right type. */
  private loadSub(sub: Subtitle): Promise<LoadedSub> {
    const have = this.loadedSubs.find((s) => s.id === sub.id);
    if (have) return Promise.resolve(have);
    const loads = this.subLoads;
    let load = loads.get(sub.id);
    if (!load) {
      load = this.fetchSub(sub).finally(() => loads.delete(sub.id));
      loads.set(sub.id, load);
    }
    return load;
  }

  private async fetchSub(sub: Subtitle): Promise<LoadedSub> {
    const session = this.session;
    const res = await fetch(api.subtitleUrl(sub.id));
    if (!res.ok) throw new Error(`Subtitle ${sub.lang}: HTTP ${res.status}`);
    const type = (res.headers.get("content-type") ?? "").split(";")[0].trim();
    const format = MIME_FORMATS[type] ?? sub.format ?? "srt";
    if (format === "ttml") throw new Error("TTML subtitles aren't supported in the browser");
    const text = await res.text();
    if (session !== this.session) throw new Error("The episode was left");
    const { id, lang } = sub;
    const loaded: LoadedSub =
      format === "ass"
        ? { id, lang, format, text }
        : {
            id,
            lang,
            format,
            src: URL.createObjectURL(
              new Blob([format === "srt" ? srtToVtt(text) : text], { type: "text/vtt" }),
            ),
          };
    this.loadedSubs = [...this.loadedSubs, loaded];
    return loaded;
  }

  /** Shows a side-loaded subtitle, fetching it first if needed. False if it can't be loaded. */
  async selectSubtitle(sub: Subtitle, chosen = true): Promise<boolean> {
    if (chosen) {
      this.subChoice++;
      this.subtitleError = null;
      this.keepSub = null;
      this.chosenSubs = [
        ...this.chosenSubs.filter((c) => c.id !== sub.id),
        { id: sub.id, lang: sub.lang },
      ];
    }
    const { session, subChoice, current: link } = this;
    // The viewer moved on, or picked something else, while it was being fetched.
    const late = () => session !== this.session || subChoice !== this.subChoice;
    try {
      await this.loadSub(sub);
    } catch (e) {
      if (late()) return true;
      if (chosen) this.subtitleError = e instanceof Error ? e.message : String(e);
      return false;
    }
    if (late()) return true;
    const auto = !this.isChosen(sub.id);
    // An automatic pick also gives way to whatever was shown or turned off by then.
    if (
      !chosen &&
      (this.current !== link || this.subtitlesOff || !this.givesWay(auto ? [] : [sub]))
    )
      return true;
    if (auto && this.embeddedSub >= 0) return true;
    this.subtitle = sub.id;
    this.subtitleAuto = auto;
    this.subtitlesOff = false;
    if (this.embeddedSub >= 0) {
      this.embeddedSub = -1;
      this.embeddedTrack = null;
      this.engine?.setEmbeddedSub(-1);
    }
    await this.showSubtitle(sub.id);
    return true;
  }

  /** WebVTT tracks are drawn by the screen; ASS goes to libass (JASSUB) over the video. */
  private async showSubtitle(id: string) {
    const text = this.loadedSubs.find((s) => s.id === id && s.format === "ass")?.text;
    if (!text) return this.dropJassub();
    const load = this.loads;
    const wanted = () => load === this.loads && this.subtitle === id;
    try {
      const { default: JASSUB } = await import("jassub");
      const video = this.video;
      if (!wanted() || !video) return;
      const first = !this.jassub;
      this.jassub ??= new JASSUB({ video, subContent: text, queryFonts: "local" });
      this.jassub.timeOffset = -this.subtitleDelay / 1000;
      // It has nothing to give a new subtitle to until its worker has started.
      await this.jassub.ready;
      if (!wanted() || !this.jassub) return;
      if (!first) await this.jassub.renderer.setTrack(text);
      await this.drawPaused(this.jassub, video);
    } catch (e) {
      console.warn("Couldn't draw the subtitle", e);
      if (wanted()) this.subtitleError = "This browser can't draw this subtitle";
    }
  }

  /**
   * Draws the subtitle on a paused video: JASSUB does that with each new picture, and there is none. It only gets its
   * fonts once it has tried to draw, so this takes a few times.
   */
  private async drawPaused(jassub: JASSUB, video: HTMLVideoElement) {
    for (const wait of [0, 300, 1000]) {
      await sleep(wait);
      if (jassub !== this.jassub || !video.paused) return;
      const { currentTime: mediaTime, videoWidth: width, videoHeight: height } = video;
      if (width)
        await jassub.manualRender({ mediaTime, width, height, expectedDisplayTime: 0 }, true);
    }
  }

  private dropJassub() {
    this.jassub?.destroy().catch(() => {});
    this.jassub = null;
  }

  selectEmbedded(id: number) {
    this.subChoice++;
    this.chosenSubs = [];
    this.showEmbedded(id);
  }

  private showEmbedded(id: number) {
    this.subtitle = null;
    this.subtitleError = null;
    this.subtitlesOff = false;
    this.keepSub = null;
    this.dropJassub();
    this.embeddedSub = id;
    this.engine?.setAssDelay?.(this.subtitleDelay);
    this.engine?.setEmbeddedSub(id);
    this.embeddedTrack = this.engine?.embeddedTextTrack?.() ?? null;
  }

  subtitlesOffNow() {
    this.subChoice++;
    this.subtitle = null;
    this.subtitleError = null;
    this.subtitlesOff = true;
    this.keepSub = null;
    this.embeddedSub = -1;
    this.embeddedTrack = null;
    this.engine?.setEmbeddedSub(-1);
    this.dropJassub();
  }

  /** C on the keyboard: off, then each loaded subtitle in turn. */
  cycleSubtitle() {
    const subs = this.loadedSubs;
    const i = subs.findIndex((s) => s.id === this.subtitle);
    const next = subs[i + 1];
    if (next) void this.selectSubtitle({ id: next.id, lang: next.lang, url: "" });
    else this.subtitlesOffNow();
  }

  /** Shows the subtitle on screen [ms] later than its file says, or earlier if it is negative. */
  setSubtitleDelay(ms: number) {
    if (this.delayKey == null) return;
    this.delays[this.delayKey] = ms;
    // Text tracks follow [subtitleDelay] by themselves.
    if (this.jassub && this.video) redrawWith(this.jassub, this.video, ms);
    this.engine?.setAssDelay?.(ms);
  }

  /** Has [line] start now: the viewer hears it. */
  syncSubtitle(line: SubtitleLine) {
    if (this.video) this.setSubtitleDelay(delayTo(line, this.video.currentTime * 1000));
  }

  /** The lines of the subtitle on screen; of one in the stream, those that have loaded. */
  subtitleLines(): SubtitleLine[] {
    const ass = this.loadedSubs.find((s) => s.id === this.subtitle)?.text;
    if (ass) return tidyLines(assLines(ass));
    return tidyLines(
      this.engine?.assLines?.() ?? (this.textTrack ? trackLines(this.textTrack) : []),
    );
  }

  // ---- progress, skips, the end ----------------------------------------------------------------------------

  private tick() {
    const v = this.video;
    const item = this.item;
    // At the end [onEnded] is about to need the last place it got to.
    if (!v || !item || !this.engine || v.ended) return;
    // A paused video says nothing once the data it was waiting for is there.
    const ready = v.readyState >= HAVE_FUTURE_DATA;
    if (ready) this.buffering = false;
    if (this.status === "loading") {
      if (this.holding) return this.settleSound();
      // Neither does one that starts paused, or that the browser won't play before a click.
      if (!v.paused || !ready || v.error) return;
      this.status = "playing";
      this.message = null;
      this.paused = true;
      this.pictured = true;
    }
    this.position = v.currentTime;
    this.duration = isFinite(v.duration) ? v.duration : 0;
    this.buffered = bufferedEnd(v);
    if (this.status !== "playing") return;
    const pos = this.position;
    const dur = this.duration;
    if (!v.paused) {
      this.playStartedAt ??= Date.now();
      if (
        !this.recordedSuccess &&
        Date.now() - this.playStartedAt >= SUCCESS_AFTER_SECONDS * 1000
      ) {
        this.recordedSuccess = true;
        if (this.current) api.reportLink(this.current.id, true).catch(() => {});
      }
      this.saveProgress();
      if (!this.buffering) this.checkSound(v);
      if (!this.engine) return;
      this.prefetchNext(item, pos, dur);
    }
    const mode = this.settings?.skip_segments ?? "prompt";
    if (dur > 0 && !this.skipsRequested) {
      this.skipsRequested = true;
      this.loadSkips(item, dur);
    }
    const range = currentSkip(this.skips, pos);
    const offer = range && mode !== "off" && !this.skipped.has(range) ? range : null;
    // Not under a drag, which only passes through.
    if (mode === "auto" && offer && !this.scrubbing) this.skipNow(offer);
    else if (offer !== this.skip) this.skip = offer;
    if ("mediaSession" in navigator && dur > 0)
      try {
        navigator.mediaSession.setPositionState({
          duration: dur,
          position: Math.min(pos, dur),
          playbackRate: v.playbackRate,
        });
      } catch {
        // Some browsers reject a position state while the duration settles.
      }
  }

  /**
   * Has the server look up the next episode's links near the end, so it starts at once, and again when they have got
   * too old to be used.
   */
  private prefetchNext(item: Item, pos: number, dur: number) {
    if (!this.hasNext || dur <= 0 || pos <= dur * PREFETCH_FRACTION) return;
    if (Date.now() - this.prefetchedAt <= LINK_TTL_MS) return;
    this.prefetchedAt = Date.now();
    this.prefetch?.();
    this.prefetch = streamLinks(item.details.provider, itemAt(item, item.index + 1).data, {
      link: () => {},
      subtitle: () => {},
      error: () => {},
      done: () => (this.prefetch = undefined),
    });
  }

  private loadSkips(item: Item, duration: number) {
    const d = item.details;
    const ep = episodeOf(item);
    const episode = ep?.episode;
    const anime = d.kind === "anime" && (d.malId != null || d.aniListId != null);
    // Same rule as SkipRule.eligible (shared/.../Rules.kt): AniSkip for anime, IntroDB for TV series only.
    const imdb = d.kind === "series" && !!d.imdbId;
    if (episode == null || !(anime || imdb)) return;
    if (this.settings?.skip_segments === "off") return;
    api
      .skips({
        episode,
        duration,
        malId: d.malId,
        aniListId: d.aniListId,
        imdbId: d.imdbId,
        season: ep?.season,
      })
      .then((ranges) => {
        if (this.item === item) this.skips = ranges;
      })
      .catch(() => {});
  }

  skipNow(range = this.skip) {
    if (!range || !this.video) return;
    this.skipped.add(range);
    this.seekTo(range.end);
    this.skip = null;
  }

  private progressRequest(): ProgressRequest | null {
    const item = this.item;
    if (!item || !this.current || this.duration <= 0 || this.position <= 0) return null;
    return {
      provider: item.details.provider,
      url: item.details.url,
      data: item.data,
      position: this.position,
      duration: this.duration,
      label: this.label,
    };
  }

  /** Where the video is, or where it will start while its link still loads (it is at 0 until then). */
  private now(): number {
    const playing = this.status === "playing" || this.status === "ended";
    return this.video && this.engine && playing ? this.video.currentTime : this.position;
  }

  private saveProgress(force = false) {
    this.position = this.now();
    const req = this.progressRequest();
    if (!req) return;
    const now = Date.now();
    if (!force && now - this.lastSaved < 5000) return;
    this.lastSaved = now;
    this.noteProgress(isWatched(this.position, this.duration));
    api.progress(req).then(
      () => force && this.onProgressSaved?.(),
      () => {},
    );
  }

  /** Keeps the player's own episode list in step with what the server is told. */
  private noteProgress(watched: boolean) {
    const ep = this.item && episodeOf(this.item);
    if (!ep) return;
    const { position, duration } = this;
    // The server doesn't take "watched" back either.
    watched ||= !!ep.progress?.watched;
    ep.progress = { position, duration, watched, updated: Date.now() };
  }

  /** The page is closing: a request that outlives it. */
  saveOnExit() {
    const req = this.progressRequest();
    if (req) api.progressBeacon(req);
  }

  private onEnded() {
    const item = this.item;
    // Another episode may have been opened just as this one ended.
    if (!item || !this.engine || this.status === "ended") return;
    const v = this.video;
    // One that ends right after it started hasn't been looked at yet.
    if (v && isFinite(v.duration)) this.duration = v.duration;
    // The video itself says it got to the end, wherever the file broke off. In a hidden tab the browser may let the last
    // [tick] be a minute old.
    const since = ((Date.now() - this.notedAt) / 1000) * (v?.playbackRate ?? 1);
    if (endedEarly(this.position + since, this.duration)) {
      void this.onLinkFailed("the file breaks off");
      return;
    }
    this.paused = true;
    const dur = this.duration;
    this.position = dur;
    this.noteProgress(true);
    api
      .progress({
        provider: item.details.provider,
        url: item.details.url,
        data: item.data,
        watched: true,
        position: dur,
        duration: dur,
        label: this.label,
      })
      .then(
        () => this.onProgressSaved?.(),
        () => {},
      );
    this.status = "ended";
    // Another source picked now starts over.
    this.startAt = 0;
    if (this.settings?.autoplay_next && this.hasNext) {
      clearInterval(this.countdown);
      this.upNext = 5;
      const at = Date.now() + this.upNext * 1000;
      this.countdown = setInterval(() => {
        if (this.upNext == null) return clearInterval(this.countdown);
        this.upNext = Math.round((at - Date.now()) / 1000);
        if (this.upNext <= 0) this.next();
      }, 1000);
    } else this.message = "Finished";
  }

  cancelUpNext() {
    clearInterval(this.countdown);
    this.upNext = null;
  }

  /** The viewer goes on watching this episode after its end. */
  private leaveEnd() {
    if (this.status !== "ended") return;
    this.cancelUpNext();
    this.status = "playing";
    this.message = null;
  }

  next() {
    if (this.item && this.hasNext) this.episodeAt(this.item.index + 1);
  }

  prev() {
    if (this.item && this.hasPrev) this.episodeAt(this.item.index - 1);
  }

  episodeAt(index: number) {
    const item = this.item;
    if (!item || index < 0 || index >= item.episodes.length) return;
    // They may have been changed since the last episode started.
    api.settings().then(
      (s) => (this.settings = s),
      () => {},
    );
    this.openItem(itemAt(item, index), null);
  }

  retry() {
    const r = this.request;
    this.stayPaused = false;
    if (this.item) this.renew(null);
    else if (r) void this.start(r.target, r.at, r.link, r.subs, r.linkId);
  }

  /** A link picked in the sources sheet: keeps the position when switching mid-episode. */
  pick(link: Link) {
    this.linkChoice++;
    this.noteState();
    this.stayPaused = false;
    void this.play(link);
  }

  /** A link picked on the device controlling this one. */
  async pickById(id: string) {
    const choice = ++this.linkChoice;
    const link = await this.fromList((l) => l.links.find((x) => x.id === id));
    if (link && choice === this.linkChoice) this.pick(link);
  }

  /** A subtitle picked on the device controlling this one. */
  async selectSubtitleById(id: string) {
    const choice = ++this.subChoice;
    const sub = await this.fromList((l) => l.subtitles.find((x) => x.id === id));
    if (sub && choice === this.subChoice) await this.selectSubtitle(sub);
  }

  /** Looks something up in the list, which is loaded again if it isn't there: another device may have a newer one. */
  private async fromList<T>(find: (list: SourceList) => T | undefined): Promise<T | undefined> {
    const { list, session } = this;
    if (!list) return undefined;
    let found = find(list);
    if (!found && list.done) list.load();
    while (!found && !list.done) {
      await sleep(250);
      if (session !== this.session) return undefined;
      found = find(list);
    }
    return found;
  }

  /** Subtitles chosen in the sources sheet, added when the next link starts. */
  addChosenSubs(ids: string[]) {
    for (const id of ids) if (!this.isChosen(id)) this.chosenSubs.push({ id });
    this.adoptSubtitles();
  }

  close() {
    this.saveProgress(true);
    this.reset();
    const { list } = this;
    this.list = null;
    sources.release(list);
    this.open = false;
    this.minimized = false;
    this.scrubbing = false;
    this.resumeAfterScrub = false;
    this.item = null;
    this.request = null;
    if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => {});
    if ("mediaSession" in navigator) navigator.mediaSession.metadata = null;
  }

  // ---- media keys and the OS media controls ------------------------------------------------------------------

  private updateMediaSession() {
    if (!("mediaSession" in navigator) || !this.item) return;
    const d = this.item.details;
    const art = this.episode?.poster ?? d.poster;
    navigator.mediaSession.metadata = new MediaMetadata({
      title: this.label ?? d.name,
      artist: this.label ? d.name : undefined,
      artwork: art ? [{ src: art }] : [],
    });
    const handlers: [MediaSessionAction, MediaSessionActionHandler | null][] = [
      ["play", () => this.paused && this.toggle()],
      ["pause", () => !this.paused && this.toggle()],
      ["seekbackward", (e) => this.seekBy(-(e.seekOffset ?? prefs.value.seekStep))],
      ["seekforward", (e) => this.seekBy(e.seekOffset ?? prefs.value.seekStep)],
      ["seekto", (e) => e.seekTime != null && this.seekTo(e.seekTime)],
      ["previoustrack", this.hasPrev ? () => this.prev() : null],
      ["nexttrack", this.hasNext ? () => this.next() : null],
    ];
    for (const [action, fn] of handlers)
      try {
        navigator.mediaSession.setActionHandler(action, fn);
      } catch {
        // Unsupported action in this browser.
      }
  }

  // ---- controls --------------------------------------------------------------------------------------------

  toggle() {
    const v = this.video;
    if (!v) return;
    if (!this.engine || v.error || this.held) {
      // The link is still on its way, or another one after an error, and will start like this.
      this.paused = this.stayPaused = !this.paused;
      return;
    }
    // dash.js was told how to start this one, so for something else it has to start over.
    if (this.status === "loading" && this.engine.kind === "dash") {
      this.stayPaused = !this.paused;
      if (this.current) void this.play(this.current, this.autoPicked);
      return;
    }
    if (this.status === "ended") {
      this.leaveEnd();
      v.currentTime = 0;
      this.position = 0;
    }
    if (v.paused) this.playVideo(v);
    else v.pause();
  }

  seekTo(seconds: number) {
    const v = this.video;
    if (!v) return;
    const to = Math.max(0, Math.min(seconds, this.duration || seconds));
    const ended = this.status === "ended";
    // Going to the end again would only start the next countdown.
    if (ended && to >= this.duration - 1) return;
    this.leaveEnd();
    this.position = to;
    if (this.status !== "playing") this.startAt = to;
    if (!this.engine) return;
    v.currentTime = to;
    // It had stopped because it was over, not because the viewer paused it.
    if (ended && !this.scrubbing) this.playVideo(v);
  }

  seekBy(seconds: number) {
    this.seekTo(this.now() + seconds);
  }

  /** A swipe-seek starts: hold the video still so the sound doesn't run on under the finger. */
  beginScrub() {
    const v = this.video;
    if (!v || this.scrubbing) return;
    this.scrubbing = true;
    this.resumeAfterScrub = !this.isPaused(v) || this.status === "ended";
    v.pause();
  }

  /** The finger lifted: carry on playing if it was playing before. */
  endScrub() {
    if (!this.scrubbing) return;
    this.scrubbing = false;
    if (this.resumeAfterScrub && this.engine && this.video && this.status !== "ended")
      this.playVideo(this.video);
    this.resumeAfterScrub = false;
  }

  setRate(rate: number) {
    if (!this.video) return;
    // A speed that is picked takes a lock's place.
    this.speedLock = null;
    // The default is what every new stream starts at.
    this.video.defaultPlaybackRate = rate;
    this.video.playbackRate = rate;
  }

  /** Stays at [rate] once the finger lifts, until [unlockRate] goes back to [from]. */
  lockRate(rate: number, from: number) {
    this.setRate(rate);
    this.speedLock = from;
  }

  unlockRate() {
    if (this.speedLock != null) this.setRate(this.speedLock);
  }

  /** Plays at [rate] until [releaseRate], unless [lockHeld] keeps it. `SpeedHold` in `shared/` does the same. */
  holdRate(rate: number) {
    if (!this.video) return;
    // Held again under a lock, or after a release that never arrived: the way back stays.
    this.heldFrom ??= this.speedLock ?? this.video.playbackRate;
    this.video.playbackRate = rate;
  }

  lockHeld() {
    if (this.video && this.heldFrom != null) this.lockRate(this.video.playbackRate, this.heldFrom);
  }

  unlockHeld() {
    if (!this.video) return;
    const held = this.video.playbackRate;
    this.unlockRate();
    // Still held until the release.
    this.video.playbackRate = held;
  }

  releaseRate() {
    if (this.video && this.heldFrom != null)
      this.video.playbackRate =
        this.speedLock == null ? this.heldFrom : this.video.defaultPlaybackRate;
    this.heldFrom = null;
  }
}

export const webPlayer = new WebPlayer();
