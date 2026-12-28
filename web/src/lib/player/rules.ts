import { compareLinks, linkPriority, linkVisible } from "../ranking";
import type { Link, SkipRange, SourceProfile, Subtitle } from "../types";
import { normalizeLanguage } from "./audio";

/** The priority at which auto-play usually stops waiting for more links (`SourceProfile.AUTO_PLAY_PRIORITY`). */
export const AUTO_PLAY_PRIORITY = 10;

/** The same in a profile, which can set its own. */
export const autoPlayPriority = (profile: Pick<SourceProfile, "autoPlayPriority"> | undefined) =>
  profile?.autoPlayPriority ?? AUTO_PLAY_PRIORITY;

/** Progress rules shared with the mpv session and the phone's player (`Watched` in Rules.kt). */
export const WATCHED_FRACTION = 0.9;
export const PREFETCH_FRACTION = 0.85;
export const SUCCESS_AFTER_SECONDS = 15;

/** Links resolved longer ago than this are resolved again before the next play (`LinkExpiry` in Rules.kt). */
export const LINK_TTL_MS = 5 * 60_000;
/** How long the source that was playing is waited for in a list resolved again, before any link will do. */
export const SAME_SOURCE_WAIT_MS = 10_000;

/**
 * Whether a failed link calls for resolving the episode's links again instead of trying the next one. Stream addresses
 * expire: the list is old, and either this very link is [wanted], because it had been playing or the viewer picked it,
 * or no other is [left] to try. Rules.kt (`LinkExpiry.renew`) has the same rule; keep them in step.
 */
export const shouldRenewLinks = (ageMs: number, wanted: boolean, left: boolean) =>
  ageMs > LINK_TTL_MS && (wanted || !left);

/** Whether two links are the same source's same file, in lists that were resolved at different times. */
export const sameSource = (a: Link, b: Link) =>
  a.source === b.source && a.name === b.name && a.quality === b.quality;

/** As in Cloudstream: on fallback, once every link is in, or as soon as one reaches the auto-play priority. */
export const autoPlayReady = (
  fallback: boolean,
  done: boolean,
  bestPriority: number,
  profile: SourceProfile | undefined,
) => fallback || done || bestPriority >= autoPlayPriority(profile);

/** Playable links the profile shows, best first. */
export function rankedLinks(
  links: Link[],
  profile: SourceProfile | undefined,
  failed: Set<string>,
  current?: string | null,
): Link[] {
  return links
    .filter((l) => l.playable && linkVisible(l, profile, failed, current))
    .sort((a, b) => compareLinks(a, b, profile));
}

/** The link auto-play takes now, `null` to keep waiting, or `"none"` when nothing is left to try. */
export function autoPick(
  links: Link[],
  profile: SourceProfile | undefined,
  failed: Set<string>,
  tried: Set<string>,
  done: boolean,
  fallback: boolean,
): Link | null | "none" {
  const candidates = rankedLinks(links, profile, failed).filter((l) => !tried.has(l.id));
  const best = candidates[0];
  if (best && autoPlayReady(fallback, done, linkPriority(best, profile), profile)) return best;
  return done && !best ? "none" : null;
}

/** Silent links auto-play tries before it settles for the first one. */
export const MAX_SILENT_LINKS = 5;

/**
 * [autoPick] once some links turned out to have audio this browser can't decode. A source's files are mostly encoded
 * alike, so links from the other sources go first, and it gives up after a few rather than walking through them all.
 */
export function autoPickAudible(
  links: Link[],
  profile: SourceProfile | undefined,
  failed: Set<string>,
  tried: Set<string>,
  done: boolean,
  fallback: boolean,
  silent: { sources: Set<string>; links: number },
): Link | null | "none" {
  if (silent.links >= MAX_SILENT_LINKS) return "none";
  const others = links.filter((l) => !silent.sources.has(l.source));
  const pick = autoPick(others, profile, failed, tried, done, fallback);
  return pick === "none" ? autoPick(links, profile, failed, tried, done, fallback) : pick;
}

/**
 * Whether a file is playing its picture without any audio. Browsers have no decoder for Dolby or DTS tracks and, for a
 * plain file, report no error. Muting doesn't matter: a muted track is still decoded. Firefox has no such counters, so
 * there it's never known.
 */
export function playsSilently(video: {
  webkitAudioDecodedByteCount?: number;
  webkitVideoDecodedByteCount?: number;
}): boolean {
  return video.webkitAudioDecodedByteCount === 0 && (video.webkitVideoDecodedByteCount ?? 0) > 0;
}

/**
 * Chromium has decoded some of a file's sound by the time it can start, so [playsSilently] can be asked before any of it
 * plays. Other browsers aren't known to.
 */
export const decodesAhead = (userAgent: string) => /Chrom(e|ium)\//.test(userAgent);

const sourceLabel = /[([]([^()[\]]+)[)\]]\s*$/;

/** Source labels are supplied by some aggregate providers as a suffix, e.g. "English (Reanime)". */
export function subtitleMatchesSource(lang: string, source: string, name: string): boolean {
  const label = sourceLabel.exec(lang)?.[1]?.trim().toLowerCase();
  if (!label) return false;
  return [source, name].some((v) => {
    const value = v.toLowerCase();
    if (value === label) return true;
    const after = value.charAt(label.length);
    return value.startsWith(label) && !!after && !/[\p{L}\p{N}]/u.test(after);
  });
}

/** In a preferred language (English for now), by label. */
export const preferredLanguage = (lang: string) => normalizeLanguage(lang) === "en";

/** English first, then this link's source within each language group; other sources only once done. */
export function orderSubtitles(
  subs: Subtitle[],
  link: Link | null | undefined,
  done: boolean,
): Subtitle[] {
  const matching = link
    ? subs.filter((s) => subtitleMatchesSource(s.lang, link.source, link.name))
    : [];
  const ordered = done ? [...matching, ...subs.filter((s) => !matching.includes(s))] : matching;
  return ordered.sort(
    (a, b) => Number(preferredLanguage(b.lang)) - Number(preferredLanguage(a.lang)),
  );
}

/** The range [pos] is inside, ignoring its last second so a seek to the end doesn't count. */
export const currentSkip = (ranges: SkipRange[], pos: number) =>
  ranges.find((r) => pos >= r.start && pos < r.end - 1) ?? null;

export const isWatched = (position: number, duration: number) =>
  duration > 0 && position >= duration * WATCHED_FRACTION;

/**
 * Whether a file that stopped at [position] broke off there rather than ended: browsers can report one that was cut short
 * as an ordinary end. Rules.kt (`Watched.endedEarly`) has the same rule; keep them in step.
 */
export const endedEarly = (position: number, duration: number) =>
  duration > 0 && !isWatched(position, duration);

/**
 * Where a horizontal drag of [fraction] of the width lands. The curve is gentle near the start, so short drags move
 * less and a full-width drag moves up to [reach] seconds (or the whole of a short video). A [reach] of 0 is the length
 * of the video.
 */
export function scrubPosition(
  from: number,
  fraction: number,
  duration: number,
  reach = 180,
): number {
  const span = Math.max(30, Math.min(duration, reach || duration));
  const offset = Math.sign(fraction) * Math.min(Math.abs(fraction), 1.2) ** 1.6 * span;
  return Math.min(Math.max(from + offset, 0), Math.max(duration, 0));
}

/** How long the skip button stays over a picture without the controls; it starts again for every range. */
export const SKIP_PROMPT_MS = 10_000;

/** With the controls it is always there, and it never goes from under the pointer or the focus ([held]). */
export const skipShown = (ranOut: boolean, controls: boolean, held: boolean) =>
  controls || held || !ranOut;

export const skipName = (r: SkipRange) =>
  ({ op: "opening", ed: "ending", recap: "recap" })[r.type] ?? "segment";
