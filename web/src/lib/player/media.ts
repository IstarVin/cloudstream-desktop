// What the file or stream being played is made of, as the player words it under the title: the picture's dynamic range,
// then the language, speakers and codec of the sound.

import { languageName } from "../link-text";
import type { ConvertInfo, VideoRange } from "../types";

export interface MediaDetails {
  range?: VideoRange | null;
  /** The sound's language tag. */
  lang?: string | null;
  /** How many channels, or for HLS what its manifest says, like "16/JOC". */
  channels?: number | string | null;
  /** As ffprobe names it ("eac3") or as a manifest does ("ec-3", "mp4a.40.2"). */
  codec?: string | null;
}

const RANGES: Record<VideoRange, string> = {
  DOLBY_VISION: "Dolby Vision",
  HDR10: "HDR10",
  HLG: "HLG",
};

// By the start of the codec's name.
const CODECS: [string, string][] = [
  ["eac3", "E-AC3"],
  ["ec-3", "E-AC3"],
  ["ac3", "AC3"],
  ["ac-3", "AC3"],
  ["ac-4", "AC-4"],
  ["truehd", "TrueHD"],
  ["mlpa", "TrueHD"],
  ["dts", "DTS"],
  ["aac", "AAC"],
  ["mp4a.40", "AAC"],
  ["mp4a.a5", "AC3"],
  ["mp4a.a6", "E-AC3"],
  ["mp4a.69", "MP3"],
  ["mp4a.6b", "MP3"],
  ["mp3", "MP3"],
  ["opus", "Opus"],
  ["vorbis", "Vorbis"],
  ["flac", "FLAC"],
  ["pcm", "PCM"],
];

/** The codec of a track, from its name or a MIME type with a `codecs` parameter; null for one nobody knows. */
export function codecName(codec: string | null | undefined): string | null {
  const own = /codecs="?([^",]+)/.exec(codec ?? "")?.[1] ?? codec;
  const name = own?.trim().toLowerCase();
  return (name && CODECS.find(([start]) => name.startsWith(start))?.[1]) || null;
}

/** "Stereo", "5.1": the speakers a channel count stands for. */
function layout(channels: number | string | null | undefined): string | null {
  // HLS appends what else is in the track ("16/JOC" is Atmos), where the count is of objects and not of speakers.
  if (typeof channels === "string" && channels.includes("JOC")) return "Atmos";
  const n = Number(channels);
  if (!Number.isInteger(n) || n <= 0) return null;
  return { 1: "Mono", 2: "Stereo", 6: "5.1", 8: "7.1" }[n] ?? `${n} channels`;
}

/** The parts to show, those that are known; empty if none is. */
export function mediaParts({ range, lang, channels, codec }: MediaDetails): string[] {
  const tag = lang && lang.toLowerCase() !== "und" ? lang : null;
  return [
    range && RANGES[range],
    tag && languageName(tag),
    layout(channels),
    codecName(codec),
  ].filter((part): part is string => !!part);
}

/** Of a probed file, with the audio track at [track] or else the one a browser starts with. */
export function probedDetails(info: ConvertInfo, track?: number): MediaDetails {
  const audio =
    info.audio.find((t) => t.index === track) ?? info.audio.find((t) => t.default) ?? info.audio[0];
  return {
    range: info.videoRange,
    lang: audio?.lang,
    channels: audio?.channels,
    codec: audio?.codec,
  };
}

/** The range a manifest's video codec or transfer characteristics stand for. */
export function streamRange(
  codecs: string | null | undefined,
  transfer: "PQ" | "HLG" | null | undefined,
): VideoRange | null {
  if (/\b(dvh1|dvhe|dva1|dvav|dav1)\b/i.test(codecs ?? "")) return "DOLBY_VISION";
  return transfer === "PQ" ? "HDR10" : transfer === "HLG" ? "HLG" : null;
}
