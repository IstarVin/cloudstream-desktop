import { describe, expect, it } from "vite-plus/test";
import shared from "../../../../testdata/subtitle-line-cases.json";
import {
  assBlockLine,
  assLines,
  assText,
  cuesAt,
  delayCues,
  delayTo,
  describeDelay,
  lineAt,
  lineProgress,
  tidyLines,
  trackLines,
} from "./subtitle-lines";

// The same cases as the Kotlin tests (SubtitleLinesTest).
describe("the shared cases", () => {
  it.each(shared.tidy)("$name", (c) => expect(tidyLines(c.lines)).toEqual(c.expected));
  it.each(shared.ass)("reads $raw", (c) => expect(assText(c.raw)).toBe(c.expected));
  it.each(shared.at)("finds the line at $time", (c) => {
    const lines = shared.starts.map((start) => ({ start, end: start + 500, text: "Line" }));
    expect(lineAt(lines, c.time)).toBe(c.expected);
  });
  it.each(shared.progress)("tells the progress from $start to $end at $time", (c) =>
    expect(lineProgress({ start: c.start, end: c.end, text: "Line" }, c.time)).toBe(c.expected),
  );
  it.each(shared.delays)("delays $start to $position", (c) =>
    expect(delayTo({ start: c.start, end: c.start + 1000, text: "Line" }, c.position)).toBe(
      c.expected,
    ),
  );
  it.each(shared.descriptions)("describes $delay", (c) =>
    expect(describeDelay(c.delay)).toBe(c.expected),
  );
});

describe("ASS", () => {
  it("reads the events by their format, with commas in the text", () => {
    const file = [
      "[Script Info]",
      "Dialogue: not one",
      "[V4+ Styles]",
      "Format: Name, Fontname",
      "[Events]",
      "Format: Start, End, Style, Text",
      "Comment: 0:00:00.00,0:00:01.00,Default,Left out",
      "Dialogue: 0:01:02.50,1:00:00.00,Default,{\\i1}Well, yes,\\Nno",
      "Dialogue: broken",
    ].join("\r\n");
    expect(assLines(file)).toEqual([{ start: 62_500, end: 3_600_000, text: "Well, yes,\nno" }]);
  });

  it("reads a Matroska block", () => {
    const text = "7,0,Default,,0,0,0,,{\\an8}Oh, hello";
    expect(assBlockLine({ track: 3, start: 1500, duration: 500, text })).toEqual({
      start: 1500,
      end: 2000,
      text: "Oh, hello",
    });
  });
});

describe("delayCues", () => {
  const cue = (startTime: number, endTime: number) => ({ startTime, endTime });
  const track = (...cues: object[]) => ({ cues }) as unknown as TextTrack;

  it("counts every delay from the file's times", () => {
    const cues = [cue(1, 2), cue(10, 12)];
    delayCues(track(...cues), 1500);
    expect(cues).toEqual([cue(2.5, 3.5), cue(11.5, 13.5)]);
    delayCues(track(...cues), -3000);
    expect(cues).toEqual([cue(0, 0), cue(7, 9)]);
    expect(trackLines(track(...cues)).map((l) => l.start)).toEqual([1000, 10_000]);
    delayCues(track(...cues), 0);
    expect(cues).toEqual([cue(1, 2), cue(10, 12)]);
  });

  it("moves the cues that arrive later, and the others not again", () => {
    const cues = [cue(1, 2)];
    delayCues(track(...cues), 1000);
    cues.push(cue(5, 6));
    delayCues(track(...cues), 1000);
    expect(cues).toEqual([cue(2, 3), cue(6, 7)]);
  });

  it("tells whether what is on screen may have changed, and what is due then", () => {
    const cues = [cue(1, 2), cue(1.5, 3)];
    expect(delayCues(track(...cues), 0)).toBe(false);
    expect(delayCues(track(...cues), 1000)).toBe(true);
    expect(delayCues(track(...cues), 1000)).toBe(false);
    expect(cuesAt(track(...cues), 2)).toEqual([cues[0]]);
    expect(cuesAt(track(...cues), 2.5)).toEqual(cues);
    expect(cuesAt(track(...cues), 3)).toEqual([cues[1]]);
    expect(cuesAt(track(...cues), 4)).toEqual([]);
  });
});
