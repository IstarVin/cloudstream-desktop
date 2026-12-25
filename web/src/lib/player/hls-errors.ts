/** What hls.js reports, by the value of its `ErrorDetails`, about a segment it couldn't get or read. */
const SEGMENT_ERRORS = new Set([
  "fragLoadError",
  "fragLoadTimeOut",
  "fragParsingError",
  "fragDecryptError",
  "keyLoadError",
  "keyLoadTimeOut",
]);

/** How long segments may go on failing once there is nothing left to play. */
const PATIENCE_MS = 2_500;

/** The parts of hls.js's error data that count here. */
interface HlsError {
  details: string;
  frag?: { type: string; gap?: boolean } | null;
  /** hls.js goes on with another quality. */
  levelRetry?: boolean;
}

/**
 * Tells when to give up a stream whose segments don't come. hls.js asks for them again and again, even when the host
 * refuses them for good. That does no harm while there is something left to play, but a viewer who is waiting is better
 * off with the next link.
 */
export class SegmentFailures {
  /** Since when nothing has come, for the picture (`main`) and for sound of its own (`audio`). */
  private readonly since = new Map<string, number>();

  /** A segment of this [type] can be played. */
  loaded(type: string) {
    this.since.delete(type);
  }

  /** Whether [error], which hls.js itself means to get over, is one too many. [waiting] when nothing is left to play. */
  tooMany(error: HlsError, waiting: boolean, now = performance.now()): boolean {
    const { details, frag, levelRetry } = error;
    if (!frag || frag.type === "subtitle" || !SEGMENT_ERRORS.has(details)) return false;
    const since = this.since.get(frag.type) ?? now;
    this.since.set(frag.type, since);
    // It skips a gap.
    return waiting && !levelRetry && !frag.gap && now - since >= PATIENCE_MS;
  }
}
