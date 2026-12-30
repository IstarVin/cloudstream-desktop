import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import type { AttachOptions, Engine, EngineCallbacks } from "./player/engine";
import type { Details, Episode, Link, Settings, Stream, Subtitle } from "./types";

const server = vi.hoisted(() => ({
  details: vi.fn(),
  settings: vi.fn(),
  stream: vi.fn(),
  resume: vi.fn(),
  reportLink: vi.fn(async () => {}),
  progress: vi.fn(async () => {}),
  reachable: vi.fn(async () => true),
  convertInfo: vi.fn(),
  skips: vi.fn(async () => []),
  subtitleUrl: (id: string) => `/sub/${id}`,
}));
const lists = vi.hoisted(() => ({ open: [] as { data: string; fresh: boolean; on: Handlers }[] }));
interface Handlers {
  link(l: Link): void;
  subtitle(s: Subtitle): void;
  error(m: string): void;
  lost(): void;
  done(): void;
}
vi.mock("./api", () => ({
  api: server,
  ApiError: class extends Error {
    constructor(
      message: string,
      readonly status: number,
    ) {
      super(message);
    }
  },
  episodeLabel: (e: Episode) => `E${e.episode}`,
  streamLinks: (_: string, data: string, on: Handlers, fresh = false) => {
    lists.open.push({ data, fresh, on });
    return () => {};
  },
}));
vi.mock("./cast.svelte", () => ({ cast: {} }));
vi.mock("./player.svelte", () => ({ player: {} }));
vi.mock("./play-target.svelte", () => ({ playTarget: {} }));
vi.mock("./toast.svelte", () => ({ toasts: {} }));

/** What was attached to the video, newest last, with the switches a test uses to make it fail. */
interface Attached {
  link: string;
  at: number;
  on: EngineCallbacks;
  options: AttachOptions;
  destroyed: boolean;
}
const attached: Attached[] = [];
/** Embedded subtitles of the next streams. */
let inStream: string[] = [];
/** What plays the next streams. */
let kind: Engine["kind"] = "hls";
/** Holds [attach] back until it resolves, to change things while a stream loads. */
let holdAttach: Promise<void> | null = null;

vi.mock("./player/engine", () => {
  function engine(kind: Engine["kind"], video: FakeVideo, entry: Attached): Engine {
    const names = [...inStream];
    video.load(entry.at);
    attached.push(entry);
    return {
      kind,
      audioTracks: () => [],
      setAudio: () => {},
      levels: () => [],
      level: () => -1,
      setLevel: () => {},
      embeddedSubs: () => names.map((label, id) => ({ id, label })),
      setEmbeddedSub: () => {},
      destroy() {
        entry.destroyed = true;
        video.empty();
      },
    };
  }
  return {
    preload: () => {},
    convertedTracks: () => [],
    attachConverted: (
      video: FakeVideo,
      stream: Stream,
      _info: unknown,
      at: number,
      _audio: number,
      on: EngineCallbacks,
    ) => {
      const link = `converted ${stream.url}`;
      return engine("converted", video, { link, at, on, options: {}, destroyed: false });
    },
    attach: async (
      video: FakeVideo,
      stream: Stream,
      at: number,
      on: EngineCallbacks,
      options: AttachOptions,
    ) => {
      await holdAttach;
      return engine(kind, video, { link: stream.url, at, on, options, destroyed: false });
    },
  };
});

/** What was drawn of styled (ASS) subtitles: each "text at time". JASSUB draws with every new picture by itself. */
const drawn: string[] = [];
vi.mock("jassub", () => ({
  default: class {
    ready = Promise.resolve();
    destroy = async () => {};
    renderer = { setTrack: async (text: string) => void (this.text = text) };
    private text: string;
    constructor(options: { subContent: string }) {
      this.text = options.subContent;
    }
    async manualRender({ mediaTime }: { mediaTime: number }) {
      drawn.push(`${this.text} at ${mediaTime}`);
    }
  },
}));

const { ApiError } = await import("./api");
const { sources } = await import("./sources.svelte");
const { webPlayer: p } = await import("./web-player.svelte");

class FakeVideo {
  paused = true;
  error: { code: number } | null = null;
  currentTime = 0;
  duration = NaN;
  readyState = 0;
  videoWidth = 1920;
  videoHeight = 1080;
  volume = 1;
  muted = false;
  playbackRate = 1;
  defaultPlaybackRate = 1;
  buffered = { length: 0, start: () => 0, end: () => 0 };
  webkitVideoDecodedByteCount = 100;
  webkitAudioDecodedByteCount = 100;
  load(at: number) {
    this.currentTime = at;
    this.duration = 1400;
    this.readyState = 4;
    this.error = null;
  }
  /** `video.load()` on nothing: it pauses without a word. */
  empty() {
    Object.assign(this, { paused: true, currentTime: 0, readyState: 0, error: null });
  }
  /** A file breaks off. The browser tells of that, and then that it has paused. */
  fail() {
    this.error = { code: 2 };
    playing().on.onFatal("Media error 2");
    this.pause();
  }
  /** Not any more once it has been sent elsewhere, so playing it then goes on from there. */
  get ended() {
    return this.currentTime >= this.duration;
  }
  play = vi.fn(async () => {
    if (this.ended) this.currentTime = 0;
    this.paused = false;
    p.onVideoEvent("play");
    p.onVideoEvent("playing");
  });
  pause() {
    if (this.paused) return;
    this.paused = true;
    p.onVideoEvent("pause");
  }
  finish() {
    Object.assign(this, { paused: true, currentTime: this.duration });
    p.onVideoEvent("pause");
    p.onVideoEvent("ended");
  }
}

const MINUTE = 60_000;
let video: FakeVideo;
/** Fetching a subtitle's file. */
const fetchSub = vi.fn<(url: string) => Promise<Response>>();
const subtitleFile = (ok = true) =>
  new Response("WEBVTT", { status: ok ? 200 : 404, headers: { "content-type": "text/vtt" } });

const link = (id: string, source = id, over: Partial<Link> = {}) =>
  ({
    id,
    source,
    name: source,
    quality: 1080,
    qualityLabel: "1080p",
    type: "M3U8",
    playable: true,
    order: 0,
    score: 0.5,
    ...over,
  }) as Link;
const sub = (id: string, lang = "English"): Subtitle => ({ id, lang, url: `x/${id}` });
const details = (over: Partial<Details> = {}) =>
  ({
    provider: "P",
    url: "u",
    name: "Show",
    type: "TvSeries",
    kind: "series",
    tags: [],
    episodes: ["e1", "e2", "e3"].map((data, i) => ({ data, name: null, episode: i + 1 })),
    ...over,
  }) as unknown as Details;
const target = { provider: "P", url: "u", data: "e1" };

/** A promise for a test to keep in its own time. */
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((r) => (resolve = r));
  return { promise, resolve };
}

/** Answers the latest request for links. */
function answer(links: Link[], subs: Subtitle[] = [], done = true) {
  const { on } = lists.open.at(-1)!;
  for (const l of links) on.link(l);
  for (const s of subs) on.subtitle(s);
  if (done) on.done();
}
const pass = (ms: number) => vi.advanceTimersByTimeAsync(ms);
const playing = () => attached.at(-1)!;

/** Opens an episode with these links and lets it play up to [at]. */
async function watch(links: Link[], at = 0, subs: Subtitle[] = []) {
  const started = p.start(target);
  answer(links, subs);
  await started;
  await pass(300);
  await reach(at);
}
/** Lets the player notice that the video has got to [at]. */
async function reach(at: number) {
  video.currentTime = at;
  await pass(500);
}

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal("document", {});
  vi.stubGlobal("fetch", fetchSub);
  fetchSub.mockReset().mockImplementation(async () => subtitleFile());
  attached.length = 0;
  lists.open.length = 0;
  inStream = [];
  kind = "hls";
  holdAttach = null;
  server.details.mockReset().mockImplementation(async () => details());
  server.settings.mockReset().mockResolvedValue({
    source_profiles: [],
    autoplay_best: true,
    autoplay_next: true,
  } as unknown as Settings);
  server.stream
    .mockReset()
    .mockImplementation(async (id: string) => ({ url: id, type: "M3U8", proxied: true }));
  server.resume.mockReset().mockResolvedValue({});
  server.reachable.mockReset().mockResolvedValue(true);
  server.reportLink.mockClear();
  server.progress.mockClear();
  video = new FakeVideo();
  p.bind(video as unknown as HTMLVideoElement);
});
afterEach(() => {
  p.close();
  sources.list = null;
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("starting", () => {
  it("waits to hear where the episode was left", async () => {
    const left = deferred<{ position: number }>();
    server.resume.mockReturnValue(left.promise);
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(1000);
    expect(attached).toHaveLength(0);
    left.resolve({ position: 600 });
    await pass(0);
    expect(playing().at).toBe(600);
  });

  it("asks for that again when the connection breaks", async () => {
    server.resume.mockRejectedValueOnce(new TypeError("Failed to fetch"));
    server.resume.mockResolvedValue({ position: 600 });
    await watch([link("a")], 600);
    expect(attached.map((a) => a.at)).toEqual([600]);
  });

  it("doesn't wait for that forever, nor jump there later", async () => {
    const left = deferred<{ position: number }>();
    server.resume.mockReturnValue(left.promise);
    const started = p.start(target);
    answer([link("a"), link("b")]);
    await started;
    await pass(5000);
    expect(playing().at).toBe(0);
    left.resolve({ position: 600 });
    await reach(3);
    playing().on.onFatal("gone");
    await pass(0);
    expect(playing().at).toBe(3);
  });

  it("starts a live stream where it is now", async () => {
    server.details.mockResolvedValue(details({ kind: "live" }));
    await watch([link("a"), link("b")], 300);
    expect(server.resume).not.toHaveBeenCalled();
    playing().on.onFatal("gone");
    await pass(0);
    expect(attached.map((a) => [a.link, a.at])).toEqual([
      ["a", 0],
      ["b", 0],
    ]);
  });

  it("fills in a title that started from its download, without loading it again", async () => {
    const whole = deferred<Details>();
    const saved = details({ partial: true, episodes: [details().episodes[0]] });
    server.details.mockImplementation((_p, _u, _s, play) =>
      play ? Promise.resolve(saved) : whole.promise,
    );
    await watch([link("d", "Downloaded")], 100);
    expect(server.details).toHaveBeenCalledWith("P", "u", undefined, "e1");
    expect(p.hasNext).toBe(false);
    whole.resolve(details());
    await pass(0);
    expect(p.hasNext).toBe(true);
    expect(attached).toHaveLength(1);
  });

  it("plays a downloaded copy with auto-play off, without asking", async () => {
    server.settings.mockResolvedValue({ source_profiles: [], autoplay_best: false });
    await watch([link("d", "Downloaded"), link("a")]);
    expect(playing().link).toBe("d");
    expect(p.pickSource).toBe(false);
  });

  it("looks for links before the details are in", () => {
    server.details.mockReturnValue(new Promise(() => {}));
    void p.start(target);
    expect(lists.open.map((l) => l.data)).toEqual(["e1"]);
  });

  it("keeps to the title asked for last", async () => {
    const slow = deferred<Details>();
    server.details.mockReturnValueOnce(slow.promise);
    void p.start({ ...target, url: "slow", data: "s1" });
    await p.start(target);
    slow.resolve(details({ url: "slow", name: "Slow" }));
    await pass(0);
    expect(p.item?.details.name).toBe("Show");
  });

  it("asks again for a title that wouldn't load", async () => {
    server.details.mockRejectedValueOnce(new Error("Provider is down"));
    await p.start(target, 90);
    expect([p.status, p.message]).toEqual(["error", "Provider is down"]);
    p.retry();
    answer([link("a")]);
    await pass(300);
    expect([playing().link, playing().at, p.status]).toEqual(["a", 90, "playing"]);
  });

  it("carries on with an episode that is on already", async () => {
    await watch([link("a")], 100);
    p.minimized = true;
    video.pause();
    await p.start(target);
    expect([p.minimized, p.paused, attached.length]).toEqual([false, false, 1]);
    await p.start(target, 0);
    expect(p.status).not.toBe("playing");
  });

  it("asks for the links again when the ones here are old", async () => {
    await watch([link("a")]);
    p.close();
    await pass(6 * MINUTE);
    void p.start(target);
    expect(lists.open).toHaveLength(2);
    expect(lists.open[1].fresh).toBe(false);
  });

  it("starts paused when paused while loading", async () => {
    const stream = deferred<Stream>();
    server.stream.mockReturnValue(stream.promise);
    await watch([link("a")]);
    expect([p.status, p.paused]).toEqual(["loading", false]);
    p.toggle();
    stream.resolve({ url: "a", type: "M3U8" } as Stream);
    await pass(500);
    expect([p.status, p.paused, p.message]).toEqual(["playing", true, null]);
    expect(playing().options.autoplay).toBe(false);
    expect(video.play).not.toHaveBeenCalled();
  });

  it("shows the video when the browser won't play it unasked", async () => {
    video.play.mockRejectedValue(new Error("NotAllowedError"));
    await watch([link("a")]);
    await pass(500);
    expect([p.status, p.paused, p.message]).toEqual(["playing", true, null]);
  });
});

describe("the first picture", () => {
  it("is awaited until the video has data, and again for another episode", async () => {
    const attaching = deferred<void>();
    holdAttach = attaching.promise;
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(300);
    // A late event of an earlier stream says nothing before there is a link.
    expect([p.status, p.pictured]).toEqual(["loading", false]);
    p.onVideoEvent("loadeddata");
    expect(p.pictured).toBe(true);
    attaching.resolve();
    await pass(300);
    p.next();
    p.onVideoEvent("loadeddata");
    expect([p.status, p.pictured]).toEqual(["resolving", false]);
  });

  it("is there without any event when the browser won't start the video", async () => {
    video.play.mockRejectedValue(new Error("NotAllowedError"));
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(600);
    expect([p.status, p.paused, p.pictured]).toEqual(["playing", true, true]);
  });

  it("stays shown while another link takes over mid-episode", async () => {
    await watch([link("a"), link("b")], 300);
    video.fail();
    expect(p.pictured).toBe(true);
    await pass(300);
    expect([playing().link, p.pictured]).toEqual(["b", true]);
  });
});

describe("changing links", () => {
  it("keeps the place when the picked source fails before it plays", async () => {
    await watch([link("a"), link("b"), link("c")], 700);
    server.stream.mockRejectedValueOnce(new Error("HTTP 403"));
    p.pick(p.list!.links[1]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["c", 700]);
  });

  it("lets go of a stream that was replaced while it loaded", async () => {
    const held = deferred<void>();
    holdAttach = held.promise;
    await watch([link("a"), link("b")]);
    p.pick(p.list!.links[1]);
    await pass(0);
    held.resolve();
    await pass(0);
    const [a, b] = attached;
    expect([a.link, a.options.wanted!(), a.destroyed]).toEqual(["a", false, true]);
    expect([b.link, b.options.wanted!(), b.destroyed]).toEqual(["b", true, false]);
    a.on.onFatal("late");
    await pass(0);
    expect(p.current?.id).toBe("b");
  });

  it("tells a link whether there are others to go on with", async () => {
    await watch([link("a"), link("b")]);
    expect([playing().link, playing().options.others]).toEqual(["a", true]);
    playing().on.onFatal("404");
    await pass(500);
    expect([playing().link, playing().options.others]).toEqual(["b", false]);
  });

  it("gives a failed link that is picked again another chance", async () => {
    await watch([link("a"), link("b")], 100);
    playing().on.onFatal("gone");
    await pass(0);
    expect([p.current?.id, [...p.failed]]).toEqual(["b", ["a"]]);
    p.pick(p.list!.links[0]);
    await pass(0);
    expect([p.current?.id, [...p.failed]]).toEqual(["a", []]);
    playing().on.onFatal("gone again");
    await pass(0);
    expect([p.status, [...p.failed]]).toEqual(["error", ["a"]]);
  });

  it("stays paused when the link fails, and plays a source picked by hand", async () => {
    await watch([link("a"), link("b"), link("c")], 100);
    video.pause();
    video.play.mockClear();
    playing().on.onFatal("gone");
    await pass(500);
    expect([playing().link, playing().at, p.status, p.paused]).toEqual(["b", 100, "playing", true]);
    expect(video.play).not.toHaveBeenCalled();
    p.pick(p.list!.links[2]);
    await pass(500);
    expect([p.current?.id, p.paused]).toEqual(["c", false]);
  });

  it("plays on when the browser paused the file that failed", async () => {
    await watch([link("a"), link("b"), link("c"), link("d")], 100);
    video.fail();
    await pass(500);
    expect([playing().link, playing().at, p.paused]).toEqual(["b", 100, false]);
    // Unless the viewer had paused it, before or since.
    video.pause();
    video.fail();
    await pass(500);
    expect([playing().link, p.paused]).toEqual(["c", true]);
    p.toggle();
    server.reachable.mockResolvedValue(false);
    video.fail();
    await pass(500);
    expect(p.paused).toBe(false);
    p.toggle();
    server.reachable.mockResolvedValue(true);
    await pass(5000);
    expect([attached.length, playing().link, p.paused, video.paused]).toEqual([4, "c", true, true]);
  });

  it("goes on to the next link when the browser can't play the first at all", async () => {
    video.play.mockImplementationOnce(async () => {
      video.paused = false;
      video.fail();
      throw new Error("NotSupportedError");
    });
    await watch([link("a"), link("b")]);
    await pass(500);
    expect([playing().link, p.status, p.paused]).toEqual(["b", "playing", false]);
  });

  it("falls back through its own links while the sheet shows another episode's", async () => {
    await watch([link("a"), link("b")], 100);
    sources.show({ ...target, data: "e3", title: "Show", label: null });
    answer([link("other")]);
    playing().on.onFatal("gone");
    await pass(300);
    expect(p.current?.id).toBe("b");
    expect(sources.links.map((l) => l.id)).toEqual(["other"]);
  });

  it("finds a link another device picked from a newer list", async () => {
    await watch([link("a")], 100);
    void p.pickById("z");
    expect(lists.open).toHaveLength(2);
    expect(p.current?.id).toBe("a");
    answer([link("y"), link("z")]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["z", 100]);
  });

  it("keeps to a source picked here while one picked elsewhere is still being found", async () => {
    await watch([link("a"), link("b")], 100, [sub("s1", "French")]);
    void p.pickById("z");
    void p.selectSubtitleById("t9");
    p.pick(link("b"));
    void p.selectSubtitle(sub("s1", "French"));
    answer([link("z")], [sub("t9", "German")]);
    await pass(300);
    expect([playing().link, p.subtitle]).toEqual(["b", "s1"]);
  });

  it("takes a pause while dash.js loads, which would start the video by itself", async () => {
    kind = "dash";
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(0);
    expect([p.status, p.paused, playing().options.autoplay]).toEqual(["loading", false, true]);
    p.toggle();
    await pass(0);
    expect([p.paused, playing().options.autoplay]).toEqual([true, false]);
    p.toggle();
    await pass(0);
    expect([p.paused, playing().options.autoplay, attached.length]).toEqual([false, true, 3]);
  });

  it("keeps the embedded subtitle that was on when the next stream has it too", async () => {
    inStream = ["English", "Spanish"];
    await watch([link("a"), link("b")], 100, [sub("s1")]);
    p.selectEmbedded(1);
    playing().on.onFatal("gone");
    await pass(300);
    expect([p.current?.id, p.embeddedSub, p.subtitle]).toEqual(["b", 1, null]);
  });
});

describe("links that expire", () => {
  /** Plays a link for longer than its address may last. */
  async function long(links = [link("a", "Alpha"), link("b", "Beta")]) {
    await watch(links, 100);
    await pass(6 * MINUTE);
    await reach(500);
  }

  it("gets the same source again and goes on from there", async () => {
    await long();
    p.pick(p.list!.links[1]);
    await pass(20_000);
    await reach(520);
    playing().on.onFatal("HTTP 403");
    await pass(0);
    expect(lists.open.at(-1)).toMatchObject({ data: "e1", fresh: true });
    answer([link("a2", "Alpha"), link("b2", "Beta")]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["b2", 520]);
    expect(server.reportLink).not.toHaveBeenCalledWith("b", false);
  });

  it("settles for another source when that one doesn't turn up", async () => {
    await long();
    playing().on.onFatal("HTTP 403");
    await pass(0);
    answer([link("b2", "Beta")], [], false);
    await pass(9000);
    expect(attached).toHaveLength(1);
    lists.open.at(-1)!.on.done();
    await pass(1500);
    expect(playing().link).toBe("b2");
  });

  it("does so too when the server has forgotten the link", async () => {
    await watch([link("a", "Alpha")]);
    await pass(10_000);
    await reach(40);
    server.stream.mockRejectedValueOnce(new ApiError("Unknown link", 410));
    p.pick(p.list!.links[0]);
    await pass(0);
    answer([link("a2", "Alpha")]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["a2", 40]);
  });

  it("doesn't look again for a link that a new list already got wrong", async () => {
    server.stream.mockRejectedValue(new ApiError("Unknown link", 410));
    await watch([link("a")]);
    expect(lists.open).toHaveLength(1);
    expect(p.status).toBe("error");
  });

  it("uses the list the sheet has loaded since, and goes by the age of its own", async () => {
    await watch([link("a", "Alpha"), link("b", "Beta")], 100);
    await pass(4 * MINUTE);
    sources.load({ ...target, title: "Show", label: null }, true);
    answer([link("b2", "Beta"), link("a2", "Alpha")]);
    await pass(2 * MINUTE);
    await reach(400);
    playing().on.onFatal("HTTP 403");
    await pass(300);
    expect([playing().link, playing().at, lists.open.length]).toEqual(["a2", 400, 2]);
    expect(server.reportLink).not.toHaveBeenCalledWith("a", false);
  });

  it("looks again when that one came up empty", async () => {
    await long();
    sources.load({ ...target, title: "Show", label: null }, true);
    answer([]);
    playing().on.onFatal("HTTP 403");
    await pass(0);
    answer([link("a3", "Alpha")]);
    await pass(300);
    expect([playing().link, playing().at, lists.open.length]).toEqual(["a3", 500, 3]);
  });

  it("tries the next link while the list is new", async () => {
    await watch([link("a"), link("b")], 100);
    await pass(20_000);
    playing().on.onFatal("gone");
    await pass(300);
    expect([playing().link, lists.open.length]).toEqual(["b", 1]);
    expect(server.reportLink).toHaveBeenCalledWith("a", false);
  });

  it("keeps a chosen subtitle that hadn't been fetched yet", async () => {
    const started = p.start(target, undefined, undefined, ["s2"], "a");
    server.stream.mockRejectedValueOnce(new ApiError("Unknown link", 410));
    await started;
    await pass(6 * MINUTE);
    answer([link("a", "Alpha")], [sub("s1"), sub("s2", "Spanish")]);
    await pass(300);
    expect([attached.length, lists.open.length]).toEqual([0, 2]);
    answer([link("a2", "Alpha")], [sub("t1"), sub("t2", "Spanish")]);
    await pass(300);
    expect([p.current?.id, p.subtitle]).toEqual(["a2", "t2"]);
  });

  it("keeps the subtitle, and its delay, under a new id", async () => {
    await watch([link("a", "Alpha")], 100, [sub("s1"), sub("s2", "Spanish")]);
    await p.selectSubtitle(sub("s2", "Spanish"));
    p.setSubtitleDelay(1500);
    await pass(6 * MINUTE);
    playing().on.onFatal("HTTP 403");
    await pass(0);
    answer([link("a2", "Alpha")], [sub("t1"), sub("t2", "Spanish")]);
    await pass(300);
    expect([p.current?.id, p.subtitle, p.subtitleDelay]).toEqual(["a2", "t2", 1500]);
    expect(p.loadedSubs.map((s) => s.id).sort()).toEqual(["t1", "t2"]);
  });
});

describe("a server out of reach", () => {
  it("isn't held against the link", async () => {
    await watch([link("a"), link("b")], 100);
    server.reachable.mockResolvedValue(false);
    playing().on.onFatal("Failed to fetch");
    await pass(10_000);
    expect([p.current?.id, p.message]).toEqual(["a", "Can't reach the server, trying again…"]);
    await reach(130);
    server.reachable.mockResolvedValue(true);
    await pass(15_000);
    expect(attached.map((a) => [a.link, a.at])).toEqual([
      ["a", 0],
      ["a", 130],
    ]);
    expect(p.failed).toHaveLength(0);
  });

  it("still has a link that ran out meanwhile looked up again", async () => {
    await watch([link("a"), link("b")], 100);
    await pass(20_000);
    server.reachable.mockResolvedValue(false);
    playing().on.onFatal("Failed to fetch");
    await pass(6 * MINUTE);
    server.reachable.mockResolvedValue(true);
    await pass(15_000);
    expect(attached.map((a) => a.link)).toEqual(["a", "a"]);
    playing().on.onFatal("403");
    await pass(0);
    expect(lists.open.at(-1)).toMatchObject({ data: "e1", fresh: true });
    expect(p.failed).toHaveLength(0);
  });

  it("had its links looked up again after a restart, with the source that was on", async () => {
    await watch([link("a"), link("b")], 100);
    await pass(10_000);
    server.reportLink.mockRejectedValueOnce(new ApiError("Unknown link", 410));
    video.fail();
    await pass(0);
    expect(lists.open.at(-1)).toMatchObject({ data: "e1", fresh: true });
    answer([link("b2", "b"), link("a2", "a")]);
    await pass(500);
    expect([playing().link, playing().at, p.paused]).toEqual(["a2", 100, false]);
    expect(p.failed).toHaveLength(0);
  });

  it("is waited for when it goes while the links are looked for", async () => {
    const started = p.start(target);
    await started;
    server.reachable.mockResolvedValue(false);
    lists.open.at(-1)!.on.lost();
    await pass(10_000);
    expect([p.status, p.message]).toEqual(["resolving", "Can't reach the server, trying again…"]);
    server.reachable.mockResolvedValue(true);
    await pass(15_000);
    expect([lists.open.length, p.message]).toEqual([2, "Finding links…"]);
    answer([link("a")]);
    await pass(300);
    expect([playing().link, p.status]).toEqual(["a", "playing"]);
  });

  it("still says where the next episode was left, once it is back", async () => {
    await watch([link("a")], 100);
    server.reachable.mockResolvedValue(false);
    server.resume.mockRejectedValue(new TypeError("Failed to fetch"));
    p.next();
    lists.open.at(-1)!.on.lost();
    await pass(10_000);
    server.reachable.mockResolvedValue(true);
    server.resume.mockResolvedValue({ position: 600 });
    await pass(15_000);
    answer([link("n")]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["n", 600]);
  });

  it("is given up on when another episode is opened", async () => {
    await watch([link("a")], 100);
    server.reachable.mockResolvedValue(false);
    playing().on.onFatal("Failed to fetch");
    await pass(3000);
    p.next();
    server.reachable.mockResolvedValue(true);
    await pass(20_000);
    expect(attached).toHaveLength(1);
    expect(p.item?.data).toBe("e2");
  });
});

describe("sound the server converts", () => {
  let shows = 0;
  beforeEach(() => {
    vi.stubGlobal("navigator", { userAgent: "Chrome/150.0" });
    vi.stubGlobal("MediaSource", {});
    kind = "native";
    Object.assign(video, { webkitAudioDecodedByteCount: 0 });
    server.convertInfo.mockReset().mockResolvedValue({ audio: [{ index: 0 }] });
    // The player remembers a title's silent sources.
    const url = `silent${shows++}`;
    server.details.mockImplementation(async () => details({ url }));
  });

  /** Plays a file without a sound this browser knows, until the server's conversion of it plays. */
  async function convert(links: Link[]) {
    await watch(links, 100);
    await pass(2000);
  }

  it("is asked for before the silent file has played at all", async () => {
    await watch([link("a")], 100);
    await pass(2000);
    expect([playing().link, video.play.mock.calls.length]).toEqual(["converted a", 1]);
    expect(server.convertInfo).toHaveBeenCalledOnce();
  });

  it("isn't for a file with sound, which plays as soon as it can", async () => {
    video.webkitAudioDecodedByteCount = 100;
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(0);
    expect(video.play).not.toHaveBeenCalled();
    p.onVideoEvent("canplay");
    expect([video.play.mock.calls.length, p.status]).toEqual([1, "playing"]);
    // Asked about for what it is made of, but not converted.
    expect(attached.map((a) => a.link)).toEqual(["a"]);
  });

  it("isn't asked for when the browser is late counting the sound", async () => {
    video.webkitVideoDecodedByteCount = 0;
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(0);
    p.onVideoEvent("canplay");
    expect(video.play).not.toHaveBeenCalled();
    Object.assign(video, { webkitAudioDecodedByteCount: 100, webkitVideoDecodedByteCount: 100 });
    await pass(500);
    expect([playing().link, video.play.mock.calls.length]).toEqual(["a", 1]);
    // Asked about for what it is made of, but not converted.
    expect(attached.map((a) => a.link)).toEqual(["a"]);
  });

  it("stays paused when paused before it could start", async () => {
    const started = p.start(target);
    answer([link("a")]);
    await started;
    await pass(0);
    p.toggle();
    await pass(2000);
    expect([playing().link, video.play.mock.calls.length, p.paused]).toEqual([
      "converted a",
      0,
      true,
    ]);
  });

  it("words what a file that plays by itself is made of", async () => {
    video.webkitAudioDecodedByteCount = 100;
    server.convertInfo.mockResolvedValue({
      videoRange: "DOLBY_VISION",
      audio: [{ index: 0, codec: "eac3", channels: 6, lang: "eng" }],
    });
    await watch([link("a")], 100);
    p.onVideoEvent("playing");
    await pass(0);
    expect(p.media).toEqual(["Dolby Vision", "English", "5.1", "E-AC3"]);
    p.onVideoEvent("playing");
    expect(server.convertInfo).toHaveBeenCalledOnce();
  });

  it("plays a file that has no sound to convert", async () => {
    server.convertInfo.mockResolvedValue({ audio: [] });
    await watch([link("a")], 100);
    await pass(2000);
    expect([playing().link, video.paused, p.status]).toEqual(["a", false, "playing"]);
  });

  it("is noticed while playing where the browser can't tell any earlier", async () => {
    vi.stubGlobal("navigator", { userAgent: "Version/19.0 Safari/605.1.15" });
    await watch([link("a")], 100);
    expect([playing().link, video.play.mock.calls.length]).toEqual(["a", 1]);
    await pass(2000);
    expect(playing().link).toBe("converted a");
  });

  it("goes on after the server was away", async () => {
    await convert([link("a"), link("b")]);
    await reach(200);
    expect(playing().link).toBe("converted a");
    server.reachable.mockResolvedValue(false);
    playing().on.onFatal("Failed to fetch");
    await pass(10_000);
    server.reachable.mockResolvedValue(true);
    await pass(20_000);
    expect(attached.map((a) => a.link)).toEqual(["a", "converted a", "a", "converted a"]);
    expect(playing().at).toBe(200);
  });

  it("goes on with a new address when the old one has expired", async () => {
    await convert([link("a", "Alpha"), link("b", "Beta")]);
    await pass(6 * MINUTE);
    await reach(500);
    playing().on.onFatal("HTTP 502");
    await pass(0);
    expect(lists.open.at(-1)).toMatchObject({ data: "e1", fresh: true });
    answer([link("b2", "Beta"), link("a2", "Alpha")]);
    await pass(300);
    expect([playing().link, playing().at]).toEqual(["a2", 500]);
  });

  it("is looked up again when the server was restarted before it came", async () => {
    const probe = deferred<void>();
    server.convertInfo.mockImplementation(async () => {
      await probe.promise;
      throw new ApiError("Unknown stream", 404);
    });
    await watch([link("a")], 100);
    await pass(10_000);
    server.stream.mockRejectedValue(new ApiError("Unknown link", 410));
    probe.resolve();
    await pass(2000);
    expect(lists.open.at(-1)).toMatchObject({ data: "e1", fresh: true });
  });

  it("gives way to another link when it can't be had, or to none for one picked by hand", async () => {
    await convert([link("a"), link("b")]);
    playing().on.onFatal("No ffmpeg");
    await pass(300);
    expect([playing().link, server.reportLink.mock.calls]).toEqual(["b", []]);
    server.convertInfo.mockRejectedValue(new ApiError("No ffmpeg", 501));
    p.pick(link("c"));
    await pass(3000);
    expect([playing().link, p.noSound]).toEqual(["c", true]);
    // It still counts when that one stops altogether.
    playing().on.onFatal("gone");
    await pass(300);
    expect(p.failed).toEqual(["c"]);
  });
});

describe("a file that breaks off", () => {
  it("is a link that failed, though the video says it got to the end", async () => {
    await watch([link("a"), link("b")], 300);
    video.finish();
    await pass(300);
    expect([playing().link, playing().at, p.status, p.paused]).toEqual([
      "b",
      300,
      "playing",
      false,
    ]);
    expect([p.upNext, !!p.item?.episodes[0].progress?.watched]).toEqual([null, false]);
    expect(server.progress).not.toHaveBeenCalledWith(expect.objectContaining({ watched: true }));
  });

  it("is one too when the episode was left further on", async () => {
    server.resume.mockResolvedValue({ position: 800 });
    const started = p.start(target);
    answer([link("a"), link("b")]);
    await started;
    await pass(0);
    // There is nothing at that place, so it ends before the player has had a look at it.
    video.finish();
    await pass(300);
    expect([playing().link, playing().at, p.status]).toEqual(["b", 800, "playing"]);
    expect(server.progress).not.toHaveBeenCalledWith(expect.objectContaining({ watched: true }));
  });

  it("still is one when it is tried again much later", async () => {
    await watch([link("a")], 480);
    video.finish();
    await pass(300);
    expect([p.status, p.failed]).toEqual(["error", ["a"]]);
    await pass(16 * MINUTE);
    p.pick(link("a"));
    await pass(0);
    expect(playing().at).toBe(480);
    video.finish();
    await pass(300);
    expect([p.status, p.upNext]).toEqual(["resolving", null]);
    expect(server.progress).not.toHaveBeenCalledWith(expect.objectContaining({ watched: true }));
  });

  it("isn't one whose end the viewer jumped to", async () => {
    await watch([link("a"), link("b")], 300);
    // With the controls of the browser's own floating window.
    video.currentTime = 1400;
    p.onVideoEvent("seeking");
    video.finish();
    expect([p.status, p.upNext, p.paused]).toEqual(["ended", 5, true]);
  });
});

describe("the end", () => {
  it("is noticed in a hidden tab too, whose timers run once a minute", async () => {
    await watch([link("a"), link("b")], 1230);
    vi.setSystemTime(Date.now() + MINUTE);
    video.finish();
    expect([p.status, p.failed, p.upNext]).toEqual(["ended", [], 5]);
    vi.setSystemTime(Date.now() + MINUTE);
    await pass(1000);
    expect(p.item?.data).toBe("e2");
  });

  it("counts down to the next episode and marks this one watched", async () => {
    await watch([link("a")], 1390);
    video.finish();
    expect([p.status, p.upNext]).toEqual(["ended", 5]);
    expect(p.item?.episodes[0].progress).toMatchObject({ watched: true, position: 1400 });
    // One save, and none of a position at the end as if it had been paused there.
    expect(
      server.progress.mock.calls.filter(([r]: unknown[]) => (r as { watched?: boolean }).watched),
    ).toHaveLength(1);
    await pass(5000);
    expect(p.item?.data).toBe("e2");
  });

  it("has the next episode's links looked up before it, and again when they get old", async () => {
    const lookups = () => lists.open.filter((l) => l.data === "e2").length;
    await watch([link("a")], 1100);
    expect(lookups()).toBe(0);
    await reach(1200);
    await pass(4 * MINUTE);
    expect(lookups()).toBe(1);
    await pass(2 * MINUTE);
    expect(lookups()).toBe(2);
    video.pause();
    await pass(10 * MINUTE);
    expect(lookups()).toBe(2);
  });

  it("is left by seeking back", async () => {
    await watch([link("a")], 1390);
    video.finish();
    await pass(2000);
    p.seekTo(1000);
    expect([p.status, p.upNext, p.paused, video.currentTime]).toEqual([
      "playing",
      null,
      false,
      1000,
    ]);
    await pass(10_000);
    expect(p.item?.data).toBe("e1");
  });

  it("isn't reached again by seeking further", async () => {
    await watch([link("a")], 1390);
    video.finish();
    p.cancelUpNext();
    p.seekBy(10);
    video.finish();
    expect(p.upNext).toBeNull();
  });

  it("belongs to the episode that ended", async () => {
    await watch([link("a")], 1390);
    server.progress.mockClear();
    p.next();
    p.onVideoEvent("ended");
    expect(p.status).not.toBe("ended");
    expect(server.progress).not.toHaveBeenCalledWith(expect.objectContaining({ data: "e2" }));
  });

  it("resumes after a swipe back from it", async () => {
    await watch([link("a")], 1390);
    video.finish();
    p.beginScrub();
    p.seekTo(900);
    expect([p.status, video.paused]).toEqual(["playing", true]);
    p.endScrub();
    expect(video.paused).toBe(false);
  });
});

describe("controls", () => {
  it("keeps the speed for the streams that follow", async () => {
    await watch([link("a")]);
    p.setRate(1.5);
    expect([video.playbackRate, video.defaultPlaybackRate]).toEqual([1.5, 1.5]);
  });

  it("lets go of a held speed, unless it was locked", async () => {
    await watch([link("a")]);
    p.holdRate(2);
    p.releaseRate();
    expect(video.playbackRate).toBe(1);

    p.holdRate(2);
    p.lockHeld();
    p.releaseRate();
    expect([video.playbackRate, p.speedLock]).toEqual([2, 1]);

    p.holdRate(2);
    p.unlockHeld();
    expect([video.playbackRate, p.speedLock]).toEqual([2, null]);
    p.releaseRate();
    expect(video.playbackRate).toBe(1);
  });

  it("seeks from where a loading link will start", async () => {
    await watch([link("a"), link("b")], 700);
    server.stream.mockReturnValue(new Promise(() => {}));
    p.pick(p.list!.links[1]);
    p.seekBy(10);
    expect(p.position).toBe(710);
    video.pause();
    expect(p.position).toBe(710);
  });

  it("says how far it is buffered from here, and nothing after a jump past that", async () => {
    await watch([link("a")], 100);
    video.buffered = { length: 1, start: () => 90, end: () => 160 };
    await reach(100);
    expect(p.buffered).toBe(160);
    await reach(900);
    expect(p.buffered).toBe(900);
  });
});

describe("subtitles", () => {
  /** Lets a test answer each subtitle's request itself. */
  function slowly() {
    const answers = new Map<string, (ok?: boolean) => void>();
    fetchSub.mockImplementation((url) => {
      const { promise, resolve } = deferred<Response>();
      answers.set(url.slice("/sub/".length), (ok) => resolve(subtitleFile(ok)));
      return promise;
    });
    return answers;
  }

  it("shows the first as soon as it is there, and fetches each once", async () => {
    const answers = slowly();
    await watch([link("a")], 0, [sub("s1"), sub("s2")]);
    expect([...answers.keys()]).toEqual(["s1", "s2"]);
    answers.get("s1")!();
    await pass(0);
    expect(p.subtitle).toBe("s1");
    void p.selectSubtitle(sub("s2"));
    answers.get("s2")!();
    await pass(0);
    expect(p.subtitle).toBe("s2");
    expect(fetchSub).toHaveBeenCalledTimes(2);
  });

  it("takes the next when the first is broken", async () => {
    const answers = slowly();
    await watch([link("a")], 0, [sub("s1"), sub("s2")]);
    answers.get("s2")!();
    answers.get("s1")!(false);
    await pass(0);
    expect([p.subtitle, p.subtitleError]).toEqual(["s2", null]);
  });

  it("keeps to the last choice, whichever loads first", async () => {
    const answers = slowly();
    await watch([link("a")], 0, [sub("s1", "French"), sub("s2", "German")]);
    void p.selectSubtitle(sub("s1", "French"));
    void p.selectSubtitle(sub("s2", "German"));
    answers.get("s2")!();
    await pass(0);
    answers.get("s1")!();
    await pass(0);
    expect(p.subtitle).toBe("s2");
  });

  it("delays each subtitle by itself, and none in another episode", async () => {
    await watch([link("a")], 30, [sub("s1"), sub("s2")]);
    p.syncSubtitle({ start: 27_000, end: 28_000, text: "Line" });
    expect(p.subtitleDelay).toBe(3000);
    await p.selectSubtitle(sub("s2"));
    expect(p.subtitleDelay).toBe(0);
    p.subtitlesOffNow();
    p.setSubtitleDelay(500);
    expect([p.canSync, p.subtitleDelay]).toEqual([false, 0]);
    await p.selectSubtitle(sub("s1"));
    expect([p.canSync, p.subtitleDelay]).toEqual([true, 3000]);
    const next = p.start({ ...target, data: "e2" });
    answer([link("a")], [sub("s1"), sub("s2")]);
    await next;
    await pass(300);
    expect([p.subtitle, p.subtitleDelay]).toEqual(["s1", 0]);
  });

  it("draws a styled one chosen while the video stands still", async () => {
    fetchSub.mockImplementation(
      async (url) => new Response(url.slice(-2), { headers: { "content-type": "text/x-ssa" } }),
    );
    drawn.length = 0;
    await watch([link("a")], 30, [sub("s1"), sub("s2")]);
    expect([p.subtitle, drawn]).toEqual(["s1", []]);
    video.pause();
    void p.selectSubtitle(sub("s2"));
    await pass(10);
    expect(drawn).toEqual(["s2 at 30"]);
    p.subtitlesOffNow();
    void p.selectSubtitle(sub("s1"));
    await pass(5000);
    // Again after a moment, when its fonts are there.
    expect(drawn).toEqual(["s2 at 30", "s1 at 30", "s1 at 30", "s1 at 30"]);
  });

  it("says why the chosen one can't be shown", async () => {
    const answers = slowly();
    await watch([link("a")], 0, [sub("s1", "French")]);
    void p.selectSubtitle(sub("s1", "French"));
    answers.get("s1")!(false);
    await pass(0);
    expect(p.subtitleError).toBe("Subtitle French: HTTP 404");
    p.subtitlesOffNow();
    expect(p.subtitleError).toBeNull();
  });

  it("drops one that arrives after its episode was left", async () => {
    const answers = slowly();
    await watch([link("a")], 0, [sub("s1")]);
    p.next();
    answers.get("s1")!();
    await pass(0);
    expect([p.loadedSubs.length, p.subtitle]).toEqual([0, null]);
  });

  it("doesn't take one along to the next episode that was still being drawn", async () => {
    fetchSub.mockImplementation(
      async (url) => new Response(url.slice(-2), { headers: { "content-type": "text/x-ssa" } }),
    );
    await watch([link("a"), link("b")], 100, [sub("s1")]);
    expect(p.subtitle).toBe("s1");
    // The next link draws it anew, which takes a moment on a paused video.
    video.pause();
    playing().on.onFatal("gone");
    await pass(400);
    expect([p.current?.id, p.subtitle]).toEqual(["b", "s1"]);
    p.next();
    answer([link("n")]);
    await pass(3000);
    expect([p.current?.id, p.subtitle, p.loadedSubs]).toEqual(["n", null, []]);
  });

  it("gives way to a chosen one that is found later", async () => {
    const started = p.start(target, undefined, undefined, ["s2"]);
    answer([link("a", "a", { quality: 2160 })], [sub("s1")], false);
    await started;
    lists.open.at(-1)!.on.done();
    await pass(300);
    expect(p.subtitle).toBe("s1");
    lists.open.at(-1)!.on.subtitle(sub("s3"));
    await pass(0);
    expect(p.subtitle).toBe("s1");
    lists.open.at(-1)!.on.subtitle(sub("s2", "Spanish"));
    await pass(0);
    expect(p.subtitle).toBe("s2");
    // The viewer has the last word.
    p.subtitlesOffNow();
    p.onSubtitleArrived();
    await pass(0);
    expect(p.subtitle).toBeNull();
  });

  it("adds one that is found while the link loads", async () => {
    const started = p.start(target);
    answer([link("a", "a", { quality: 2160 })], [], false);
    await started;
    video.play.mockImplementation(() => new Promise(() => {}));
    lists.open.at(-1)!.on.done();
    await pass(300);
    expect(p.status).toBe("loading");
    lists.open.at(-1)!.on.subtitle(sub("s1"));
    await pass(0);
    expect(p.subtitle).toBe("s1");
  });
});
