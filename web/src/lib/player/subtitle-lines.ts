import type { EmbeddedCue } from "../types";

/** A line of a subtitle with the times its file gives it, in milliseconds. */
export interface SubtitleLine {
  start: number;
  end: number;
  text: string;
}

// A subtitle as the list to sync it by: the viewer picks the line they hear. A delay is in milliseconds too, and a
// positive one shows the lines later. The Android app has the same rules in `SubtitleLines` (shared/).

/** Two pieces of one line can be this far apart, as ASS rounds its times. */
const JOIN_MS = 10;

/**
 * [lines] in the order they are said, without the empty ones. One that is given in pieces, as an animated sign is or a
 * WebVTT line that others overlap, is a single line.
 */
export function tidyLines(lines: SubtitleLine[]): SubtitleLine[] {
  const tidy: SubtitleLine[] = [];
  const last = new Map<string, SubtitleLine>();
  for (const line of lines.toSorted((a, b) => a.start - b.start)) {
    const text = line.text
      .split(/\r\n|\r|\n/)
      .map((l) => l.trim())
      .filter(Boolean)
      .join("\n");
    if (!text) continue;
    const before = last.get(text);
    if (before && line.start <= before.end + JOIN_MS) before.end = Math.max(before.end, line.end);
    else {
      const added = { start: line.start, end: line.end, text };
      last.set(text, added);
      tidy.push(added);
    }
  }
  return tidy;
}

/** The words of an ASS event, which has none if it draws a shape. */
export function assText(raw: string): string {
  const tags = /\{[^}]*\}/g;
  if (raw.match(tags)?.some((t) => /\\p[1-9]/.test(t))) return "";
  return raw
    .replace(tags, "")
    .replace(/\\N|\\n/g, "\n")
    .replaceAll("\\h", " ");
}

/** The place in [lines] of the last one that has started at [time] in the file, or -1 before the first. */
export function lineAt(lines: SubtitleLine[], time: number): number {
  let from = 0;
  let to = lines.length;
  while (from < to) {
    const middle = (from + to) >> 1;
    if (lines[middle].start <= time) from = middle + 1;
    else to = middle;
  }
  return from - 1;
}

/** How much of [line] has been said at [time] in the file, from 0 to 1; null before it and once it is over. */
export const lineProgress = (line: SubtitleLine, time: number): number | null =>
  time < line.start || time >= line.end ? null : (time - line.start) / (line.end - line.start);

/** The delay that has [line] start now, at [position] in the video. */
export const delayTo = (line: SubtitleLine, position: number) => Math.round(position - line.start);

/** "1.25 s later" */
export function describeDelay(delay: number): string {
  const hundredths = Math.floor((Math.abs(delay) + 5) / 10);
  if (!hundredths) return "No delay";
  return `${hundredths / 100} s ${delay > 0 ? "later" : "earlier"}`;
}

const assTime = (time: string) => {
  const [h, m, s] = time.trim().split(":").map(Number);
  return Math.round((h * 3600 + m * 60 + s) * 1000);
};

/** The text of an ASS line's fields, of which it is the last and may have commas of its own. */
const lastField = (fields: string, at: number) => fields.split(",").slice(at).join(",");

/** The lines of an ASS file. */
export function assLines(file: string): SubtitleLine[] {
  let fields = ["layer", "start", "end", "style", "name", "l", "r", "v", "effect", "text"];
  let events = false;
  const lines: SubtitleLine[] = [];
  for (const row of file.split(/\r\n|\r|\n/)) {
    if (row.startsWith("[")) events = /^\[events\]/i.test(row);
    if (!events) continue;
    const [, kind, rest] = /^(Format|Dialogue):\s*(.*)$/i.exec(row) ?? [];
    if (!kind) continue;
    if (/^f/i.test(kind)) {
      fields = rest.split(",").map((f) => f.trim().toLowerCase());
      continue;
    }
    const values = rest.split(",");
    const start = assTime(values[fields.indexOf("start")] ?? "");
    const end = assTime(values[fields.indexOf("end")] ?? "");
    if (isNaN(start) || isNaN(end)) continue;
    lines.push({ start, end, text: assText(lastField(rest, fields.length - 1)) });
  }
  return lines;
}

/** The line in a Matroska ASS block, which has its times outside: order, layer, style, name, margins, effect, text. */
export const assBlockLine = (c: EmbeddedCue): SubtitleLine => ({
  start: c.start,
  end: c.start + c.duration,
  text: assText(lastField(c.text, 8)),
});

/** The times in the file of the cues that were moved, in seconds. */
const fileTimes = new WeakMap<TextTrackCue, { start: number; end: number }>();

/**
 * Moves the cues of [track] to [delay] ms after their times in the file, which is what the browser shows them by. A
 * track that is still loading gets cues later on, so this is called again for them. True if any cue moved.
 */
export function delayCues(track: TextTrack, delay: number): boolean {
  let moved = false;
  // A copy: the browser keeps its list in the order of the times that change here.
  const cues = [...(track.cues ?? [])];
  for (const cue of cues) {
    let file = fileTimes.get(cue);
    if (!file) {
      if (!delay) continue;
      file = { start: cue.startTime, end: cue.endTime };
      fileTimes.set(cue, file);
    }
    const start = Math.max(0, file.start + delay / 1000);
    const end = Math.max(0, file.end + delay / 1000);
    if (cue.startTime === start && cue.endTime === end) continue;
    cue.startTime = start;
    cue.endTime = end;
    moved = true;
  }
  return moved;
}

/** The cues of [track] due at [seconds]. The browser's own `activeCues` lags behind a moved cue while it is paused. */
export const cuesAt = (track: TextTrack, seconds: number): TextTrackCue[] =>
  [...(track.cues ?? [])].filter((c) => c.startTime <= seconds && seconds < c.endTime);

/** The lines of a text track, with the file's times also when they are delayed. */
export const trackLines = (track: TextTrack): SubtitleLine[] =>
  [...(track.cues ?? [])].map((cue) => {
    const file = fileTimes.get(cue) ?? { start: cue.startTime, end: cue.endTime };
    return {
      start: Math.round(file.start * 1000),
      end: Math.round(file.end * 1000),
      // Without the tags for italics, voices and the like.
      text: (cue as VTTCue).getCueAsHTML?.().textContent ?? "",
    };
  });
