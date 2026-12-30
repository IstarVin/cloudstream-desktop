import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";

const wp = vi.hoisted(() => ({
  open: true,
  item: {
    details: { name: "Dune", provider: "P", url: "u", poster: "poster.jpg" },
    data: "ep2",
  } as unknown,
  request: null as unknown,
  status: "playing",
  message: null as string | null,
  subtitleError: null as string | null,
  position: 30,
  duration: 600,
  paused: false,
  label: "E2",
  episode: undefined as { poster?: string } | undefined,
  current: { id: "l1" },
  audioTracks: [{ id: 0, label: "English", selected: true }],
  loadedSubs: [
    { id: "s1", lang: "English" },
    { id: "s2", lang: "French" },
  ],
  subtitle: "s2" as string | null,
  embeddedSubs: [{ id: 3, label: "Signs" }],
  embeddedSub: -1,
  hasNext: true,
  hasPrev: false,
  failed: [] as string[],
  skip: null,
  video: null as { volume: number; pause(): void; play(): Promise<void> } | null,
  start: vi.fn(async () => {}),
  toggle: vi.fn(),
  seekBy: vi.fn(),
  seekTo: vi.fn(),
  beginScrub: vi.fn(),
  endScrub: vi.fn(),
  close: vi.fn(),
  next: vi.fn(),
  prev: vi.fn(),
  episodeAt: vi.fn(),
  skipNow: vi.fn(),
  setAudio: vi.fn(),
  selectEmbedded: vi.fn(),
  selectSubtitle: vi.fn(async () => {}),
  selectSubtitleById: vi.fn(async () => {}),
  subtitlesOffNow: vi.fn(),
  pickById: vi.fn(async () => {}),
}));

vi.mock("./web-player.svelte", () => ({ webPlayer: wp }));
vi.mock("./api", () => ({ castSocket: () => ({ send() {}, stop() {} }) }));

const { cast, defaultName, stateOf } = await import("./cast.svelte");

describe("defaultName", () => {
  it("names the browser and system", () => {
    expect(
      defaultName("Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"),
    ).toBe("Firefox on Linux");
    expect(
      defaultName(
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140 Mobile Safari/537.36",
      ),
    ).toBe("Chrome on Android");
    expect(defaultName("curl/8")).toBe("Browser");
  });
});

describe("stateOf", () => {
  it("reports the web player the way mpv's state looks", () => {
    const s = stateOf(wp as never, 80);
    expect(s).toMatchObject({
      status: "playing",
      position: 30,
      duration: 600,
      volume: 80,
      title: "Dune",
      episodeLabel: "E2",
      provider: "P",
      url: "u",
      data: "ep2",
      poster: "poster.jpg",
      hasNext: true,
    });
    expect(s.audioTracks).toEqual([
      { id: 0, type: "audio", title: "English", lang: null, selected: true, external: false },
    ]);
    expect(s.subTracks.map((t) => [t.id, t.title, t.selected])).toEqual([
      [1, "English", false],
      [2, "French", true],
      [1003, "Signs", false],
    ]);
  });

  it("is idle when closed, paused when finished", () => {
    expect(stateOf({ ...wp, open: false } as never, 100).status).toBe("idle");
    expect(stateOf({ ...wp, status: "ended" } as never, 100).status).toBe("paused");
    expect(stateOf({ ...wp, status: "loading" } as never, 100).status).toBe("resolving");
  });

  it("names the title it is opening, before its details are in", () => {
    const target = { provider: "P", url: "u2", data: "ep9", title: "Arrival" };
    const opening = { ...wp, item: null, request: { target }, status: "resolving" };
    expect(stateOf({ ...opening, message: "Loading…" } as never, 100)).toMatchObject({
      status: "resolving",
      message: "Loading…",
      title: "Arrival",
      data: "ep9",
      position: 0,
    });
    expect(stateOf({ ...opening, status: "error" } as never, 100).status).toBe("error");
  });
});

describe("receiving", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    cast.receiver = true;
  });

  it("plays a cast with its link, subtitles and position", () => {
    cast.onFrame({
      type: "play",
      request: {
        provider: "P",
        url: "u",
        data: "ep1",
        linkId: "l7",
        subtitleIds: ["s9"],
        startAt: 42,
      },
    });
    expect(wp.start).toHaveBeenCalledWith(
      { provider: "P", url: "u", data: "ep1" },
      42,
      undefined,
      ["s9"],
      "l7",
    );
  });

  it("maps commands onto the player", () => {
    const run = (cmd: string, body = {}) => cast.onFrame({ type: "command", cmd, body });
    run("toggle");
    run("seek", { seconds: -10, relative: true });
    run("seek", { seconds: 100 });
    run("watched-next");
    run("episode", { value: 3 });
    run("skip");
    run("stop");
    run("source", { linkId: "l7" });
    run("sub-add", { id: "s9" });
    expect(wp.toggle).toHaveBeenCalled();
    expect(wp.seekBy).toHaveBeenCalledWith(-10);
    expect(wp.seekTo).toHaveBeenCalledWith(100);
    expect(wp.next).toHaveBeenCalled();
    expect(wp.episodeAt).toHaveBeenCalledWith(3);
    expect(wp.skipNow).toHaveBeenCalled();
    expect(wp.close).toHaveBeenCalled();
    expect(wp.pickById).toHaveBeenCalledWith("l7");
    expect(wp.selectSubtitleById).toHaveBeenCalledWith("s9");
  });

  it("pauses and resumes only when that changes something", () => {
    const run = (cmd: string) => cast.onFrame({ type: "command", cmd, body: {} });
    run("resume");
    expect(wp.toggle).not.toHaveBeenCalled();
    run("pause");
    expect(wp.toggle).toHaveBeenCalledTimes(1);
    wp.paused = true;
    run("pause");
    expect(wp.toggle).toHaveBeenCalledTimes(1);
    run("resume");
    expect(wp.toggle).toHaveBeenCalledTimes(2);
    wp.paused = false;
  });

  it("selects tracks by the ids it reported", () => {
    const track = (type: string, id: string) =>
      cast.onFrame({ type: "command", cmd: "track", body: { type, id } });
    track("audio", "1");
    track("sub", "1003");
    track("sub", "1");
    track("sub", "no");
    expect(wp.setAudio).toHaveBeenCalledWith(1);
    expect(wp.selectEmbedded).toHaveBeenCalledWith(3);
    expect(wp.selectSubtitle).toHaveBeenCalledWith({ id: "s1", lang: "English", url: "" });
    expect(wp.subtitlesOffNow).toHaveBeenCalled();
  });

  it("sets the volume out of 100", () => {
    wp.video = { volume: 1, pause() {}, play: async () => {} };
    cast.onFrame({ type: "command", cmd: "volume", body: { value: 130 } });
    expect(wp.video.volume).toBe(1);
    cast.onFrame({ type: "command", cmd: "volume", body: { value: 25 } });
    expect(wp.video.volume).toBe(0.25);
  });

  it("ignores casts when receiving is off", () => {
    cast.receiver = false;
    cast.onFrame({ type: "play", request: { provider: "P", url: "u", data: "ep1" } });
    cast.onFrame({ type: "command", cmd: "stop", body: {} });
    expect(wp.start).not.toHaveBeenCalled();
    expect(wp.close).not.toHaveBeenCalled();
  });

  describe("a remote's drag", () => {
    beforeEach(() => {
      vi.useFakeTimers();
      vi.setSystemTime(10_000);
    });
    afterEach(() => {
      cast.command("seek", { seconds: 0 });
      vi.useRealTimers();
    });
    const scrub = (seconds: number) => cast.command("seek", { type: "scrub", seconds });

    it("moves the video now and then, ending on the newest point", () => {
      scrub(10);
      scrub(20);
      scrub(30);
      expect(wp.beginScrub).toHaveBeenCalled();
      expect(wp.seekTo.mock.calls).toEqual([[10]]);
      vi.advanceTimersByTime(200);
      expect(wp.seekTo.mock.calls).toEqual([[10], [30]]);
      expect(wp.endScrub).not.toHaveBeenCalled();
    });

    it("plays on from where the finger lifts", () => {
      scrub(10);
      scrub(20);
      cast.command("seek", { seconds: 25 });
      vi.advanceTimersByTime(5000);
      expect(wp.seekTo.mock.calls).toEqual([[10], [25]]);
      expect(wp.endScrub).toHaveBeenCalledTimes(1);
    });

    it("waits while the finger rests, and gives up on a remote that goes quiet", () => {
      scrub(10);
      vi.advanceTimersByTime(2000);
      scrub(10);
      vi.advanceTimersByTime(2000);
      expect(wp.endScrub).not.toHaveBeenCalled();
      expect(wp.seekTo).toHaveBeenCalledTimes(1);
      vi.advanceTimersByTime(1000);
      expect(wp.endScrub).toHaveBeenCalledTimes(1);
    });

    it("leaves a swipe on this player alone", () => {
      cast.command("toggle", {});
      cast.command("seek", { seconds: 25 });
      expect(wp.endScrub).not.toHaveBeenCalled();
    });
  });
});
