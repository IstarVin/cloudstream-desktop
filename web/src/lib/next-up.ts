import type { Episode } from "./types";

// Mirrors NextUp in shared/src/main/kotlin/desktop/player/Rules.kt; testdata/next-up-cases.json keeps the two in step.

/** Far enough in to resume; a few seconds of an episode opened by mistake don't count. */
const inProgress = (e: Episode) => !!e.progress && !e.progress.watched && e.progress.position > 30;

/** The audio version a title opens in: the one last watched, else "Subbed", else the first; null when episodes have none. */
export function defaultDub(episodes: Episode[]): string | null {
  const dubs = [...new Set(episodes.map((e) => e.dub).filter((x): x is string => !!x))];
  const lastWatched = (dub: string) =>
    episodes
      .filter((e) => e.dub === dub && (e.progress?.watched || inProgress(e)))
      .reduce((latest, e) => Math.max(latest, e.progress!.updated), -1);
  // Equals change nothing: nothing is watched yet, or the versions share their episodes' data and so their progress.
  let opens = dubs.find((x) => x === "Subbed") ?? dubs[0] ?? null;
  for (const x of dubs) if (opens && lastWatched(x) > lastWatched(opens)) opens = x;
  return opens;
}

/** The episode to resume: the last one in progress, else the first unwatched after the last watched one. */
export function nextUp(eps: Episode[]): Episode | undefined {
  const resumable = eps.filter(inProgress);
  if (resumable.length) return resumable[resumable.length - 1];
  let lastWatched = -1;
  eps.forEach((e, i) => e.progress?.watched && (lastWatched = i));
  return eps[lastWatched + 1] ?? eps[0];
}
