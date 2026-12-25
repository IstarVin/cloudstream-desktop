/** How much of an entry is still to watch, or null when its length isn't known. */
export function timeLeft(
  position: number | undefined,
  duration: number | undefined,
): string | null {
  if (!duration || duration <= 0) return null;
  const seconds = duration - (position ?? 0);
  if (seconds < 60) return "Under 1 min left";
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes} min left`;
  const rest = minutes % 60;
  return `${Math.floor(minutes / 60)} h${rest ? ` ${rest} min` : ""} left`;
}

/** `timeLeft` in the few letters that fit a card's corner. */
export function shortTimeLeft(
  position: number | undefined,
  duration: number | undefined,
): string | null {
  if (!duration || duration <= 0) return null;
  const minutes = Math.max(1, Math.round((duration - (position ?? 0)) / 60));
  if (minutes < 60) return `${minutes}m left`;
  const rest = minutes % 60;
  return `${Math.floor(minutes / 60)}h${rest ? ` ${rest}m` : ""} left`;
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
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 1440) return `${Math.round(minutes / 60)} h ago`;
  return new Date(time).toLocaleDateString();
}
