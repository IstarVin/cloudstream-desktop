import { afterEach, beforeEach, describe, expect, it, vi } from "vite-plus/test";
import { ConvertedStream, initLength, videoCodec } from "./converted";

const box = (type: string, ...body: number[]) =>
  new Uint8Array([0, 0, 0, body.length + 8, ...Array.from(type, (c) => c.charCodeAt(0)), ...body]);
const join = (...parts: Uint8Array[]) => new Uint8Array(parts.flatMap((p) => [...p]));

describe("initLength", () => {
  const init = join(box("ftyp", 1, 2, 3, 4), box("moov", 5, 6, 7));

  it("covers everything up to the end of moov", () => {
    expect(initLength(init)).toBe(init.length);
    expect(initLength(join(init, box("moof", 1)))).toBe(init.length);
  });

  it("waits for a header that isn't complete", () => {
    expect(initLength(new Uint8Array())).toBe(-1);
    expect(initLength(init.subarray(0, 6))).toBe(-1);
    expect(initLength(init.subarray(0, init.length - 1))).toBe(-1);
  });

  it("reads a view into a larger buffer", () => {
    expect(initLength(join(box("free"), init).subarray(8))).toBe(init.length);
  });
});

describe("videoCodec", () => {
  it("names H.264", () => {
    expect(videoCodec(box("avcC", 1, 0x64, 0x00, 0x28, 0xff))).toBe("avc1.640028");
  });

  it("names HEVC", () => {
    const main10 = box("hvcC", 1, 0x02, 0x20, 0, 0, 0, 0x90, 0, 0, 0, 0, 0, 120);
    expect(videoCodec(main10)).toBe("hev1.2.4.L120.90");
    expect(videoCodec(join(box("hvc1"), main10))).toBe("hvc1.2.4.L120.90");
    const main = box("hvcC", 1, 0x21, 0x60, 0, 0, 0, 0xb0, 0, 0, 0, 0, 0, 153);
    expect(videoCodec(main)).toBe("hev1.1.6.H153.b0");
  });

  it("names AV1", () => {
    expect(videoCodec(box("av1C", 0x81, 0x08, 0x4c, 0))).toBe("av01.0.08M.10");
  });

  it("knows no others", () => {
    expect(videoCodec(box("esds", 1, 2, 3, 4))).toBeNull();
  });
});

// ---- a browser and a server, as far as ConvertedStream can tell ---------------------------------------------------

/** What the stream's times run ahead of the file's. */
const OFFSET = 10;
const HEADER = join(box("ftyp", 1), box("moov", ...box("avcC", 1, 0x64, 0x00, 0x28)));

/** A second of picture and sound, sent as one box. Only one with a keyframe can be shown without the one before. */
interface Fragment {
  start: number;
  key: boolean;
  audio: number;
  size: number;
}

function fragmentBox({ start, key, audio, size }: Fragment): Uint8Array {
  const b = new Uint8Array(size);
  b.set(box("moof"));
  const v = new DataView(b.buffer);
  v.setUint32(0, size);
  v.setFloat64(8, start + OFFSET);
  v.setUint8(16, Number(key));
  v.setUint8(17, audio);
  return b;
}

/**
 * What's played: the length it states, the seconds its picture and sound begin and end at, how many there are between
 * keyframes, and the bytes each takes.
 */
const file = { length: 0, first: 0, media: 0, keyframes: 0, size: 0 };
/** What goes wrong with the next requests: a refusal, a late answer, or a stream cut off after some bytes. */
let faults: { refuse?: string; delay?: number; cut?: number; broken?: boolean }[];
let requests: { start: number; audio: number; signal: AbortSignal }[];
/** Milliseconds between two pieces of a stream. */
let pace: number;
/** Bytes the browser keeps at most. */
let capacity: number;
let video: FakeVideo;
let fatal: string[];

/** Converts from the keyframe before the asked time on, starting a second early, as the server does. */
function convert(start: number, audio: number): Uint8Array {
  const { first, keyframes, media, size } = file;
  const from = Math.max(0, Math.floor((start - 1 - first) / keyframes)) * keyframes + first;
  const seconds = Array.from({ length: Math.max(0, media - from) }, (_, i) => from + i);
  return join(
    HEADER,
    ...seconds.map((t) =>
      fragmentBox({ start: t, key: (t - first) % keyframes === 0, audio, size }),
    ),
  );
}

async function serve(url: string, { signal }: { signal: AbortSignal }): Promise<Response> {
  const query = new URL(url, "http://server").searchParams;
  const [start, audio] = [Number(query.get("start")), Number(query.get("audio"))];
  const fault = faults.shift() ?? {};
  requests.push({ start, audio, signal });
  if (fault.delay)
    await new Promise((r) => {
      setTimeout(r, fault.delay);
      signal.addEventListener("abort", r);
    });
  signal.throwIfAborted();
  if (fault.refuse) return Response.json({ error: fault.refuse }, { status: 503 });
  const bytes = convert(start, audio).subarray(0, fault.cut);
  let at = 0;
  return new Response(
    new ReadableStream({
      start: (c) => signal.addEventListener("abort", () => c.error(signal.reason)),
      async pull(c) {
        if (pace) await new Promise((r) => setTimeout(r, pace));
        if (signal.aborted) return;
        if (at < bytes.length) c.enqueue(bytes.slice(at, (at += 150)));
        else if (fault.broken) c.error(new TypeError("network error"));
        else c.close();
      },
    }),
  );
}

class FakeSourceBuffer extends EventTarget {
  timestampOffset = 0;
  updating = false;
  fragments: Fragment[] = [];
  /** The beginning of a box that isn't all there yet. */
  private rest = new Uint8Array();

  constructor(private readonly source: FakeMediaSource) {
    super();
  }

  get buffered() {
    const ranges: [number, number][] = [];
    for (const { start } of this.fragments) {
      const last = ranges.at(-1);
      if (last?.[1] === start) last[1]++;
      else ranges.push([start, start + 1]);
    }
    return {
      length: ranges.length,
      start: (i: number) => ranges[i][0],
      end: (i: number) => ranges[i][1],
    };
  }

  /** When it's full, drops what has been played up to the keyframe in use, and refuses the data if that isn't enough. */
  appendBuffer(data: Uint8Array) {
    const full = () => this.fragments.reduce((n, f) => n + f.size, data.length) > capacity;
    while (full()) {
      const next = this.fragments.find((f, i) => i > 0 && f.key);
      if (!next || next.start > video.currentTime)
        throw new DOMException("The buffer is full", "QuotaExceededError");
      this.fragments = this.fragments.filter((f) => f.start >= next.start);
    }
    this.update(() => this.parse(data));
  }

  remove(from: number, to: number) {
    this.update(() => this.drop(from, to));
  }

  abort() {
    if (this.source.readyState !== "open") throw new DOMException("Not open", "InvalidStateError");
    this.rest = new Uint8Array();
  }

  /** Goes on to the next keyframe, because what comes before it can't be shown without what's dropped. */
  private drop(from: number, to: number) {
    const next = this.fragments.find((f) => f.key && f.start >= to)?.start ?? Infinity;
    this.fragments = this.fragments.filter((f) => f.start < from || f.start >= next);
  }

  private update(work: () => void) {
    if (this.updating || this.source.readyState === "closed" || video.error)
      throw new DOMException("Busy, closed or failed", "InvalidStateError");
    this.source.readyState = "open";
    this.updating = true;
    queueMicrotask(() => {
      work();
      this.updating = false;
      this.dispatchEvent(new Event("updateend"));
    });
  }

  private parse(data: Uint8Array) {
    this.rest = join(this.rest, data);
    while (this.rest.length >= 8) {
      const v = new DataView(this.rest.buffer);
      const size = v.getUint32(0);
      const type = String.fromCharCode(...this.rest.subarray(4, 8));
      if (!["ftyp", "moov", "moof"].includes(type)) return video.fail("Not a box");
      if (this.rest.length < size) return;
      if (type === "moov") video.load();
      if (type === "moof") {
        const start = v.getFloat64(8) + this.timestampOffset;
        this.drop(start, start + 1);
        this.fragments.push({ start, key: !!v.getUint8(16), audio: v.getUint8(17), size });
        this.fragments.sort((a, b) => a.start - b.start);
      }
      this.rest = this.rest.slice(size);
    }
  }
}

class FakeMediaSource extends EventTarget {
  static isTypeSupported = () => true;
  readyState = "closed";
  duration = NaN;
  buffer: FakeSourceBuffer | null = null;

  addSourceBuffer() {
    return (this.buffer = new FakeSourceBuffer(this));
  }

  endOfStream() {
    if (this.readyState !== "open" || this.buffer?.updating)
      throw new DOMException("Not open, or busy", "InvalidStateError");
    this.readyState = "ended";
  }
}

class FakeVideo extends EventTarget {
  readyState = 0;
  seeking = false;
  ended = false;
  error: string | null = null;
  source: FakeMediaSource | null = null;
  private position = 0;

  set src(_: string) {
    this.source!.readyState = "open";
    setTimeout(() => this.source!.dispatchEvent(new Event("sourceopen")));
  }

  get buffered() {
    return this.source!.buffer?.buffered ?? { length: 0, start: () => NaN, end: () => NaN };
  }

  get currentTime() {
    return this.position;
  }

  set currentTime(t: number) {
    this.position = t;
    if (!this.readyState) return;
    this.readyState = 1;
    this.seeking = true;
    this.ended = false;
    setTimeout(() => this.dispatchEvent(new Event("seeking")));
  }

  load() {
    if (this.readyState) return;
    this.readyState = 1;
    setTimeout(() => this.dispatchEvent(new Event("loadedmetadata")));
  }

  fail(error: string) {
    this.error = error;
    this.source!.readyState = "ended";
  }

  /** Moves on by [seconds], as far as there's something to show. */
  play(seconds: number) {
    const b = this.buffered;
    for (let i = 0; i < b.length; i++) {
      if (this.position < b.start(i) || this.position >= b.end(i)) continue;
      this.position = Math.min(this.position + seconds, b.end(i));
      this.readyState = 4;
      this.seeking = false;
      this.ended = this.source!.readyState === "ended" && this.position === b.end(b.length - 1);
      return;
    }
    if (this.readyState > 2) this.readyState = 2;
  }
}

describe("ConvertedStream", () => {
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ["setTimeout", "clearTimeout"] });
    vi.stubGlobal("MediaSource", FakeMediaSource);
    vi.stubGlobal("fetch", serve);
    vi.spyOn(URL, "revokeObjectURL").mockReturnValue();
    vi.spyOn(URL, "createObjectURL").mockImplementation((source) => {
      video.source = source as unknown as FakeMediaSource;
      return "blob:converted";
    });
    Object.assign(file, { length: 300, first: 0, media: 300, keyframes: 2, size: 100 });
    [faults, requests, fatal, pace, capacity] = [[], [], [], 0, Infinity];
    video = new FakeVideo();
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  const start = (at: number) =>
    new ConvertedStream(
      video as unknown as HTMLVideoElement,
      { duration: file.length, offset: OFFSET, audio: [] },
      at,
      0,
      (from, audio) => `/convert?start=${from}&audio=${audio}`,
      (reason) => fatal.push(reason),
    );

  /** Lets [seconds] go by with the video playing. */
  async function run(seconds: number) {
    for (let i = 0; i < seconds * 2; i++) {
      await vi.advanceTimersByTimeAsync(500);
      video.play(0.5);
    }
  }

  const asked = () => requests.map((r) => r.start);
  /** Nothing went wrong, and the video is at [position], give or take a moment of loading. */
  function expectAt(position: number) {
    expect({ error: video.error, fatal }).toEqual({ error: null, fatal: [] });
    expect(video.currentTime).toBeGreaterThan(position - 2);
    expect(video.currentTime).toBeLessThanOrEqual(position + 0.1);
  }

  it("plays from the asked time to the end, a minute ahead", async () => {
    start(200);
    await run(20);
    expectAt(220);
    expect(video.buffered.end(0)).toBeGreaterThan(275);
    expect(video.buffered.end(0)).toBeLessThan(285);
    await run(90);
    expectAt(300);
    expect(video.ended).toBe(true);
    expect(asked()).toEqual([200]);
  });

  it.each([
    ["ends", false],
    ["breaks", true],
  ])("picks up again where a stream %s inside a box", async (_, broken) => {
    faults = [{ cut: HEADER.length + 2050, broken }];
    start(0);
    await run(40);
    expectAt(40);
    expect(asked()).toEqual([0, 20]);
  });

  it("plays on when the browser's buffer is full", async () => {
    Object.assign(file, { keyframes: 10 });
    capacity = 3000;
    start(0);
    await run(100);
    expectAt(100);
    expect(asked()).toEqual([0]);
  });

  it("plays on through a long stretch without a keyframe", async () => {
    Object.assign(file, { keyframes: 60 });
    start(0);
    await run(130);
    expectAt(130);
    expect(asked()).toEqual([0]);
  });

  it("keeps the start when a track is picked while the file is loading", async () => {
    faults = [{ delay: 3000 }];
    const stream = start(120);
    await run(1);
    stream.setAudio(1);
    await run(10);
    expectAt(130);
    expect(requests.map(({ start, audio }) => [start, audio])).toEqual([
      [120, 0],
      [120, 1],
    ]);
  });

  it("changes tracks where it's playing, without any of the old sound", async () => {
    const stream = start(120);
    await run(10);
    stream.setAudio(1);
    await run(10);
    expectAt(140);
    expect(asked()).toEqual([120, 130]);
    expect(new Set(video.source!.buffer!.fragments.map((f) => f.audio))).toEqual(new Set([1]));
    expect(requests[0].signal.aborted).toBe(true);
  });

  it("starts a new stream only for a jump outside what's buffered", async () => {
    pace = 20;
    start(100);
    await run(5);
    video.currentTime = 140;
    await run(5);
    expectAt(145);
    video.currentTime = 125;
    await run(5);
    expectAt(130);
    expect(asked()).toEqual([100]);
    video.currentTime = 20;
    await run(5);
    expectAt(25);
    // Dragging along the bar.
    for (const t of [240, 250, 260]) {
      video.currentTime = t;
      await vi.advanceTimersByTimeAsync(100);
    }
    await run(5);
    expectAt(265);
    expect(asked()).toEqual([100, 20, 260]);
  });

  it("follows the last jump when the stream for the one before still answers", async () => {
    faults = [{}, { delay: 1000 }];
    start(100);
    await run(5);
    video.currentTime = 200;
    await vi.advanceTimersByTimeAsync(1150);
    video.currentTime = 20;
    await run(5);
    expectAt(25);
    expect(asked()).toEqual([100, 200, 20]);
  });

  it("steps to the first frame of a file that starts late", async () => {
    Object.assign(file, { first: 12 });
    start(0);
    await run(5);
    expectAt(17);
    video.currentTime = 3;
    await run(5);
    expectAt(17);
    expect(asked()).toEqual([0, 3]);
  });

  it("does so too when a track is picked before the file has loaded", async () => {
    Object.assign(file, { first: 12 });
    faults = [{ delay: 3000 }];
    const stream = start(4);
    await run(1);
    stream.setAudio(1);
    await run(5);
    expectAt(17);
    expect(asked()).toEqual([4, 4]);
  });

  it("goes back to the beginning after the browser dropped it", async () => {
    Object.assign(file, { keyframes: 10 });
    [capacity, pace] = [3000, 100];
    start(0);
    // The browser has just made room, so the old stream's data keeps coming in while the jump waits for its own.
    await run(30.5);
    expect(video.buffered.start(0)).toBe(30);
    video.currentTime = 0;
    await run(5);
    expectAt(5);
    expect(asked()).toEqual([0, 0]);
  });

  it("plays again after the end", async () => {
    Object.assign(file, { length: 60, media: 60, keyframes: 10 });
    capacity = 3000;
    start(0);
    await run(65);
    expect(video.ended).toBe(true);
    video.currentTime = 5;
    await run(5);
    expectAt(10);
  });

  it("ends where the picture and sound do, when that's shortly before the file's length", async () => {
    Object.assign(file, { media: 285 });
    start(250);
    await run(45);
    expectAt(285);
    expect(video.ended).toBe(true);
    expect(asked()).toEqual([250, 285]);
  });

  it("gives up on a file that breaks off", async () => {
    Object.assign(file, { media: 60 });
    start(0);
    await run(70);
    expect(fatal).toEqual(["The file breaks off"]);
    expect(video.ended).toBe(false);
    expect(asked()).toEqual([0, 60]);
  });

  it("passes on why the server can't convert a file", async () => {
    faults = [{ refuse: "Too many streams are being converted already" }];
    start(0);
    await run(5);
    expect(fatal).toEqual(["Too many streams are being converted already"]);
    expect(asked()).toEqual([0]);
  });

  it("gives up on a stream that keeps breaking off", async () => {
    faults = Array.from({ length: 9 }, () => ({ cut: HEADER.length, broken: true }));
    start(0);
    await run(20);
    expect(fatal).toEqual(["network error"]);
    expect(asked()).toEqual([0, 0, 0]);
  });

  it("stops when it's destroyed", async () => {
    const stream = start(0);
    await run(5);
    stream.destroy();
    video.currentTime = 200;
    await run(5);
    expect(asked()).toEqual([0]);
    expect(requests[0].signal.aborted).toBe(true);
    expect(fatal).toEqual([]);
  });
});
