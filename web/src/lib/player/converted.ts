import type { ConvertInfo } from "../types";
import { endedEarly } from "./rules";

/** Seconds kept buffered past the position; the server waits when the player stops reading. */
const AHEAD = 60;
/** A jump this far past what's buffered waits for it instead of starting a new stream. */
const NEAR = 5;
const MAX_FAILURES = 3;
const MAX_INIT = 8 * 1024 * 1024;

/** Whether this browser can play a stream the server converts. */
export const canConvert = () => typeof MediaSource !== "undefined";

/** Trying again won't help. */
class Fatal extends Error {}

/** Length of the initialization segment (`ftyp` and `moov`) at the start of [data], or -1 while it isn't all there. */
export function initLength(data: Uint8Array): number {
  const view = new DataView(data.buffer, data.byteOffset, data.byteLength);
  let at = 0;
  while (at + 8 <= data.length) {
    const size = view.getUint32(at);
    const type = String.fromCharCode(...data.subarray(at + 4, at + 8));
    if (size < 8) return -1;
    at += size;
    if (type === "moov") return at <= data.length ? at : -1;
  }
  return -1;
}

const hex = (n: number) => n.toString(16).padStart(2, "0");

/** The payload of the first [type] box in [data], wherever it's nested. */
function payload(data: Uint8Array, type: string, length: number): Uint8Array | null {
  const code = Array.from(type, (c) => c.charCodeAt(0));
  for (let i = 4; i + 4 + length <= data.length; i++)
    if (code.every((c, k) => data[i + k] === c)) return data.subarray(i + 4, i + 4 + length);
  return null;
}

/** The RFC 6381 name of the picture's codec, which a media source asks for up front; null for one browsers don't play. */
export function videoCodec(init: Uint8Array): string | null {
  const avc = payload(init, "avcC", 4);
  if (avc) return `avc1.${hex(avc[1])}${hex(avc[2])}${hex(avc[3])}`;
  const hevc = payload(init, "hvcC", 13);
  if (hevc) {
    const space = ["", "A", "B", "C"][hevc[1] >> 6];
    let flags = 0;
    for (let i = 0; i < 32; i++) if (hevc[2 + (i >> 3)] & (0x80 >> (i & 7))) flags += 2 ** i;
    const constraints = [...hevc.subarray(6, 12)];
    while (constraints.length && !constraints.at(-1)) constraints.pop();
    return [
      payload(init, "hvc1", 0) ? "hvc1" : "hev1",
      `${space}${hevc[1] & 31}`,
      flags.toString(16),
      `${hevc[1] & 32 ? "H" : "L"}${hevc[12]}`,
      ...constraints.map((b) => b.toString(16)),
    ].join(".");
  }
  const av1 = payload(init, "av1C", 4);
  if (av1) {
    const level = String(av1[1] & 31).padStart(2, "0");
    const depth = av1[2] & 0x40 ? (av1[2] & 0x20 ? "12" : "10") : "08";
    return `av01.${av1[1] >> 5}.${level}${av1[2] & 0x80 ? "H" : "M"}.${depth}`;
  }
  return null;
}

/** Waits [ms], or until [signal] aborts. */
const sleep = (ms: number, signal: AbortSignal) =>
  new Promise<void>((resolve) => {
    const done = () => {
      clearTimeout(timer);
      signal.removeEventListener("abort", done);
      resolve();
    };
    const timer = setTimeout(done, ms);
    signal.addEventListener("abort", done);
  });

/**
 * Plays a file whose audio the server converts to AAC. Each stream starts where it's asked to and carries the file's
 * own times, so the position, subtitles and skips stay right; a jump outside what's buffered, or another audio track,
 * empties the buffer and starts a new stream there.
 */
export class ConvertedStream {
  private readonly source = new MediaSource();
  private readonly objectUrl = URL.createObjectURL(this.source);
  private buffer: SourceBuffer | null = null;
  private current = new AbortController();
  private running: Promise<void>;
  private filling = false;
  /** Where the running stream was asked to start. */
  private target: number;
  /** Whether the file has loaded and playback was sent to its start; until then the element's own position is 0. */
  private started = false;
  /** Whether the buffer is empty, waiting for the running stream's first picture and sound. */
  private fresh = false;
  private seekTimer: ReturnType<typeof setTimeout> | undefined;
  private destroyed = false;

  constructor(
    private readonly video: HTMLVideoElement,
    private readonly info: ConvertInfo,
    startAt: number,
    private audio: number,
    private readonly url: (start: number, audio: number) => string,
    private readonly onFatal: (reason: string) => void,
  ) {
    this.target = startAt;
    this.running = new Promise((resolve) =>
      this.source.addEventListener(
        "sourceopen",
        () => {
          this.source.duration = info.duration;
          resolve();
        },
        { once: true },
      ),
    );
    video.addEventListener("loadedmetadata", this.onMetadata, { once: true });
    video.addEventListener("seeking", this.onSeeking);
    video.src = this.objectUrl;
    this.restart(startAt);
  }

  setAudio(audio: number) {
    if (audio === this.audio) return;
    this.audio = audio;
    this.restart(this.started ? this.video.currentTime : this.target);
  }

  destroy() {
    this.destroyed = true;
    this.current.abort();
    clearTimeout(this.seekTimer);
    this.video.removeEventListener("loadedmetadata", this.onMetadata);
    this.video.removeEventListener("seeking", this.onSeeking);
    URL.revokeObjectURL(this.objectUrl);
  }

  private onMetadata = () => {
    this.started = true;
    if (this.target > 0) this.video.currentTime = this.target;
    this.skipGap();
  };

  private onSeeking = () => {
    clearTimeout(this.seekTimer);
    if (this.reachable(this.video.currentTime)) return;
    // Dragging along the bar asks for many positions; only the last one is worth a stream.
    this.seekTimer = setTimeout(() => {
      const t = this.video.currentTime;
      if (!this.destroyed && !this.reachable(t)) this.restart(t);
    }, 200);
  };

  /** Whether [t] is buffered or about to be. */
  private reachable(t: number): boolean {
    const b = this.video.buffered;
    if (!b.length) return this.filling && this.asked(t);
    const end = b.end(b.length - 1);
    if (this.filling && t >= end && t - end < NEAR) return true;
    for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.05 && t < b.end(i)) return true;
    return false;
  }

  /** Whether [t] is where the running stream was asked to start; the server begins a little before that. */
  private asked(t: number): boolean {
    return Math.abs(t - this.target) < 1;
  }

  private end(): number {
    const b = this.buffer?.buffered;
    return b?.length ? b.end(b.length - 1) : 0;
  }

  private restart(from: number) {
    this.current.abort();
    const { signal } = (this.current = new AbortController());
    this.target = from;
    this.filling = true;
    this.fresh = false;
    const before = this.running;
    this.running = (async () => {
      await before;
      if (signal.aborted) return;
      if (this.buffer) {
        await this.idle();
        if (this.source.readyState === "open") this.buffer.abort();
        this.buffer.remove(0, Infinity);
        await this.idle();
        // What's already decoded would still play for a few seconds (in the old language); a seek drops it.
        if (!this.video.seeking) this.video.currentTime = from;
      }
      this.fresh = true;
      await this.fill(from, this.audio, signal);
    })()
      .catch((e: unknown) => {
        if (!signal.aborted) this.onFatal(e instanceof Error ? e.message : String(e));
      })
      .finally(() => {
        if (!signal.aborted) this.filling = false;
      });
  }

  /** Streams from [from] to the end of the file, picking up again where a stream was cut short. */
  private async fill(from: number, audio: number, signal: AbortSignal) {
    let failures = 0;
    let at = from;
    while (!signal.aborted) {
      const before = this.end();
      let error: string | null = null;
      try {
        await this.pump(this.url(at, audio), signal);
      } catch (e) {
        if (signal.aborted) return;
        if (e instanceof Fatal) throw e;
        error = e instanceof Error ? e.message : String(e);
      }
      if (signal.aborted) return;
      const end = this.end();
      // The file's length counts its longest track, so the picture and sound may well end earlier: then asking again
      // from there brings nothing new.
      const over = end >= this.info.duration - 1 || (before > 0 && end <= before + 0.5);
      if (!error && end > 0 && over) {
        // Ending the stream here would pass a file that was cut short off as a shorter one.
        if (endedEarly(end, this.info.duration)) throw new Fatal("The file breaks off");
        await this.idle();
        if (this.source.readyState === "open") this.source.endOfStream();
        return;
      }
      failures = end > before + NEAR ? 0 : failures + 1;
      if (failures >= MAX_FAILURES) throw new Fatal(error ?? "The converted stream ended early");
      await sleep(500 * (failures + 1), signal);
      at = end || from;
    }
  }

  private async pump(url: string, signal: AbortSignal) {
    const res = await fetch(url, { signal });
    if (!res.ok || !res.body) {
      const error = (await res.json().catch(() => null)) as { error?: string } | null;
      throw new Fatal(error?.error ?? `HTTP ${res.status}`);
    }
    const reader = res.body.getReader();
    let init: Uint8Array<ArrayBuffer> | null = new Uint8Array();
    while (true) {
      const { done, value } = await reader.read();
      if (done) return;
      let chunk: Uint8Array<ArrayBuffer> = value;
      if (init) {
        const joined: Uint8Array<ArrayBuffer> = new Uint8Array(init.length + value.length);
        joined.set(init);
        joined.set(value, init.length);
        const length = initLength(joined);
        if (length < 0) {
          if (joined.length > MAX_INIT) throw new Fatal("The converted stream has no header");
          init = joined;
          continue;
        }
        this.open(joined.subarray(0, length));
        chunk = joined;
        init = null;
      }
      await this.append(chunk, signal);
      if (signal.aborted) return;
    }
  }

  /** Makes the source buffer, once the first stream has told what's in it, or readies it for another stream. */
  private open(init: Uint8Array) {
    if (this.buffer) {
      // The stream before may have been cut off inside a box, and the browser would take the rest of it from this one.
      if (this.source.readyState === "open") this.buffer.abort();
      return;
    }
    const codec = videoCodec(init);
    const type = `video/mp4; codecs="${codec},mp4a.40.2"`;
    if (!codec || !MediaSource.isTypeSupported(type))
      throw new Fatal("This browser can't play this video format");
    this.buffer = this.source.addSourceBuffer(type);
    this.buffer.timestampOffset = -this.info.offset;
  }

  private async append(chunk: Uint8Array<ArrayBuffer>, signal: AbortSignal) {
    const buffer = this.buffer!;
    while (this.end() - this.video.currentTime > AHEAD && !signal.aborted) await sleep(500, signal);
    while (!signal.aborted) {
      try {
        buffer.appendBuffer(chunk);
        break;
      } catch (e) {
        if (!(e instanceof DOMException) || e.name !== "QuotaExceededError") throw e;
        // High bitrates fill the browser's buffer sooner. It drops what has been played by itself, once the player moves
        // on. Doing that here with remove() can take the picture being shown too: it goes on to the next keyframe.
        await sleep(500, signal);
      }
    }
    await this.idle();
    if (!signal.aborted) this.skipGap();
  }

  /**
   * Steps to the first frame when the file has nothing at the asked time, because its picture or sound starts later: the
   * browser would wait there for good. Only a stream's first data tells that. Afterwards a position before the buffer is
   * a jump back to what the browser has dropped, which gets a stream of its own.
   */
  private skipGap() {
    const b = this.video.buffered;
    if (!this.started || !this.fresh || !b.length) return;
    this.fresh = false;
    const t = this.video.currentTime;
    if (this.asked(t) && b.start(0) > t) this.video.currentTime = b.start(0) + 0.05;
  }

  private idle(): Promise<void> {
    const buffer = this.buffer;
    return !buffer?.updating
      ? Promise.resolve()
      : new Promise((resolve) =>
          buffer.addEventListener("updateend", () => resolve(), { once: true }),
        );
  }
}
