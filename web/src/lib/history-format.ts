import { splitEpisodeLabel } from "./api";

/** How much of an entry is still to watch, or null when its length isn't known. */
export function timeLeft(
  position: number | undefined,
  duration: number | undefined,
): string | null {
  if (!duration || duration <= 0) return null;
  const minutes = Math.max(1, Math.round((duration - (position ?? 0)) / 60));
  if (minutes < 60) return `${minutes}m left`;
  const rest = minutes % 60;
  return `${Math.floor(minutes / 60)}h${rest ? ` ${rest}m` : ""} left`;
}

/** An episode's code and name. A name that only repeats the code's number ("Episode 4" beside "S1 E4") is left out. */
export function episodeLine(label: string | null | undefined): {
  number: string | null;
  name: string | null;
} {
  const { number, name } = splitEpisodeLabel(label);
  const repeated = name?.trim().match(/^episode 0*(\d+)$/i)?.[1];
  return { number, name: repeated && number?.endsWith(`E${repeated}`) ? null : name };
}

/** What to show in a wide frame, best first: the next stands in when one doesn't load. */
export function wideImages(entry: {
  poster: string | null;
  background?: string | null;
  episodeImage?: string | null;
}): string[] {
  return [entry.episodeImage, entry.background, entry.poster].filter((p) => p != null);
}

export function watchedAgo(time: number, now = Date.now()): string {
  const minutes = Math.round((now - time) / 60_000);
  if (minutes < 1) return "Just now";
  if (minutes < 60) return `${minutes}m ago`;
  if (minutes < 1440) return `${Math.round(minutes / 60)}h ago`;
  return new Date(time).toLocaleDateString();
}
