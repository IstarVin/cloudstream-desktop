import { mergeHomeRows } from "./home";
import { runtimeText } from "./title-rules";
import { typeLabel } from "./type-label";
import type { Details, HomePage, SearchItem } from "./types";

// Home's hero: the rules it follows, the same as on Android.

/** The source row under the hero on a phone, with the gaps above and below it. */
const SOURCE_ROW = 88;
/** From this width the source row stands on the hero, which may be this much taller for it. */
const ROW_ON_HERO = 900;
const ROW_ROOM = 80;

const clamp = (value: number, min: number, max: number) => Math.min(Math.max(value, min), max);

/**
 * The hero's height in a window. `bottomBar` is what the navigation takes at the foot: a phone keeps Continue watching's
 * heading and the top of its cards above it. On a wide window the hero takes the room the source row leaves, up to 60%
 * of the window's height.
 */
export function heroHeight(width: number, height: number, bottomBar: number): number {
  if (height < 480) return Math.round(Math.max(height * 0.6, 220));
  if (width < 600) {
    const room = height - bottomBar - SOURCE_ROW - 130;
    return Math.round(Math.max(Math.min(clamp(height * 0.82, 360, 760), room), 280));
  }
  const [share, min, max] =
    width < 840 ? [0.58, 320, 380] : width < 1200 ? [0.46, 340, 420] : [0.42, 360, 440];
  const base = clamp(width * share, min, max);
  const extra = width < ROW_ON_HERO ? 0 : clamp(height * 0.6 - base, 0, ROW_ROOM);
  return Math.round(base + extra);
}

export const heroKey = (item: Pick<SearchItem, "provider" | "url">) =>
  JSON.stringify([item.provider, item.url]);

/** The titles the hero may show: the first five of the section's first row that has any. */
export function heroCandidates(page: HomePage | undefined): SearchItem[] {
  const row = mergeHomeRows(page ? [page] : []).find((r) => r.items.length);
  return row?.items.slice(0, 5) ?? [];
}

/** Type, first genre, a film's runtime and year, whichever there are. */
export function heroMeta(
  details: Pick<Details, "type" | "kind" | "tags" | "duration" | "year">,
): string {
  const type = typeLabel(details.type);
  const genre = typeLabel(details.tags[0] ?? "");
  return [
    type,
    genre.toLowerCase() === type.toLowerCase() ? "" : genre,
    details.kind === "movie" && details.duration ? runtimeText(details.duration) : "",
    details.year,
  ]
    .filter(Boolean)
    .join(" · ");
}

/** The page `step` away from the open one, round the ends. */
export function stepPage(pages: string[], open: string, step: number): string {
  const at = Math.max(pages.indexOf(open), 0);
  return pages[(at + step + pages.length) % pages.length] ?? open;
}

/** Which way a drag turns the page: 1 the next, -1 the previous, 0 if it isn't a swipe. */
export function swipeStep(dx: number, dy: number, rtl: boolean): number {
  if (Math.abs(dx) < 40 || Math.abs(dx) <= Math.abs(dy)) return 0;
  return dx < 0 === rtl ? -1 : 1;
}

export function keyStep(key: string, rtl: boolean): number {
  const step = key === "ArrowRight" ? 1 : key === "ArrowLeft" ? -1 : 0;
  return rtl ? -step : step;
}

type Pictures = Pick<Details, "background" | "poster">;

/** What stands on a title's page: its backdrop, or its poster when there is none or it is among the `failed`. */
export function heroPicture(details: Pictures, failed: string[] = []): string | undefined {
  return (
    [details.background, details.poster].find((p) => p?.trim() && !failed.includes(p)) ?? undefined
  );
}

/**
 * Whether a poster that has loaded is wide enough to be a backdrop itself, as many sources' are. One nearer to a square
 * would lose too much of its height to a wide window.
 */
export function isLandscape(image: Pick<HTMLImageElement, "naturalWidth" | "naturalHeight">) {
  return image.naturalHeight > 0 && image.naturalWidth >= image.naturalHeight * 1.3;
}

/**
 * Whether the candidates' details show that the source has pictures: true as soon as one has, false once all have
 * loaded without one, and unknown while any is still to come or has failed (null).
 */
export function hasPictures(details: (Pictures | null | undefined)[]): boolean | undefined {
  if (details.some((d) => d && heroPicture(d))) return true;
  return details.length && details.every((d) => d) ? false : undefined;
}

/** The sources known to have no pictures, after what was just learnt about one. Only the latest are kept. */
export function notePictures(bare: string[], source: string, has: boolean): string[] {
  const others = bare.filter((name) => name !== source);
  return has ? others : [...others, source].slice(-20);
}

// Not "home-hero-bare", which older versions filled with sources that do have posters.
const BARE_KEY = "home-hero-no-pictures";

export function readBare(): string[] {
  try {
    const saved: unknown = JSON.parse(localStorage.getItem(BARE_KEY) ?? "[]");
    return Array.isArray(saved) ? saved.filter((name) => typeof name === "string") : [];
  } catch {
    return [];
  }
}

const SOURCE_KEY = "home-hero-source";

/** The source Home last showed, which may never have been picked by hand. */
export function readLastSource(): string | null {
  try {
    return localStorage.getItem(SOURCE_KEY);
  } catch {
    return null;
  }
}

export function saveLastSource(name: string) {
  try {
    localStorage.setItem(SOURCE_KEY, name);
  } catch {
    // Private mode: the next start guesses without it.
  }
}

export function saveBare(names: string[]) {
  try {
    localStorage.setItem(BARE_KEY, JSON.stringify(names));
  } catch {
    // Private mode: the source gets a placeholder again next time.
  }
}
