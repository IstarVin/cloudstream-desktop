import type { Episode } from "./types";

// The title page's rules, the same as on Android.

/**
 * Whether a season's episodes are cards rather than the list: a short season with pictures of its own. It takes the whole
 * season, not what a search leaves of it.
 */
export const showsCards = (season: Pick<Episode, "poster">[]) =>
  season.length <= 20 && season.some((e) => !!e.poster);

/** Finding an episode is worth a field from this many in one audio version. */
export const offersFind = (episodes: number) => episodes > 20;

/** Below this many, the next episode is never far enough away to jump to. */
export const offersJump = (episodes: number) => episodes > 12;

/** A movie's length: "2h 5m", "2h", "45m". */
export function runtimeText(minutes: number): string {
  const hours = Math.floor(minutes / 60);
  return [hours ? `${hours}h` : "", minutes % 60 || !hours ? `${minutes % 60}m` : ""]
    .filter(Boolean)
    .join(" ");
}
