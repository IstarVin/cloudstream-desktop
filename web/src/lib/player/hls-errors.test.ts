import { ErrorDetails } from "hls.js";
import { describe, expect, it } from "vite-plus/test";
import { SegmentFailures } from "./hls-errors";

const error = (details: string = ErrorDetails.FRAG_LOAD_ERROR, type = "main", more = {}) => ({
  details,
  frag: { type },
  ...more,
});

describe("SegmentFailures", () => {
  it("gives up after a few seconds without anything to play", () => {
    const failures = new SegmentFailures();
    expect(failures.tooMany(error(), true, 0)).toBe(false);
    expect(failures.tooMany(error(), true, 1000)).toBe(false);
    expect(failures.tooMany(error(), true, 3000)).toBe(true);
  });

  it("goes on trying while there is something left to play", () => {
    const failures = new SegmentFailures();
    for (let at = 0; at < 60_000; at += 3000)
      expect(failures.tooMany(error(), false, at)).toBe(false);
    expect(failures.tooMany(error(), true, 60_000)).toBe(true);
  });

  it("starts over once a segment has come", () => {
    const failures = new SegmentFailures();
    failures.tooMany(error(), true, 0);
    failures.loaded("main");
    expect(failures.tooMany(error(), true, 3000)).toBe(false);
  });

  it("notices sound that is missing while the picture comes", () => {
    const failures = new SegmentFailures();
    const audio = error(ErrorDetails.FRAG_LOAD_ERROR, "audio");
    failures.tooMany(audio, true, 0);
    failures.loaded("main");
    expect(failures.tooMany(audio, true, 3000)).toBe(true);
  });

  it("counts segments that come but can't be read, and missing keys", () => {
    for (const details of [
      ErrorDetails.FRAG_LOAD_TIMEOUT,
      ErrorDetails.FRAG_PARSING_ERROR,
      ErrorDetails.FRAG_DECRYPT_ERROR,
      ErrorDetails.KEY_LOAD_ERROR,
      ErrorDetails.KEY_LOAD_TIMEOUT,
    ]) {
      const failures = new SegmentFailures();
      failures.tooMany(error(details), true, 0);
      expect(failures.tooMany(error(details), true, 3000)).toBe(true);
    }
  });

  it("leaves another quality and gaps to hls.js", () => {
    const failures = new SegmentFailures();
    failures.tooMany(error(), true, 0);
    const other = error(undefined, "main", { levelRetry: true });
    expect(failures.tooMany(other, true, 3000)).toBe(false);
    const gap = { ...error(), frag: { type: "main", gap: true } };
    expect(failures.tooMany(gap, true, 3000)).toBe(false);
    expect(failures.tooMany(error(), true, 3000)).toBe(true);
  });

  it("doesn't mind subtitles, nor errors about something else", () => {
    const failures = new SegmentFailures();
    for (const at of [0, 3000]) {
      expect(failures.tooMany(error(undefined, "subtitle"), true, at)).toBe(false);
      expect(failures.tooMany(error(ErrorDetails.BUFFER_STALLED_ERROR), true, at)).toBe(false);
      expect(failures.tooMany({ details: ErrorDetails.FRAG_LOAD_ERROR }, true, at)).toBe(false);
    }
  });
});
