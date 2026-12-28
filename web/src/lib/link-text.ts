// How the player and the remote word what the server and the stream say in ids and shorthand. The Android app says the
// same (player/LinkText.kt).

const STREAMS: Record<string, string> = {
  M3U8: "HLS",
  VIDEO: "Direct file",
  DASH: "DASH",
  TORRENT: "Torrent",
  MAGNET: "Torrent",
};

/** How a link streams; a type that isn't known is shown as it came. */
export const streamType = (type: string): string => STREAMS[type] ?? type;

/** A source's record with this provider, readable on its own. */
export function recordText({ successes, failures }: { successes: number; failures: number }) {
  const total = successes + failures;
  return total ? `Worked ${successes} of ${total} times` : "Not tried yet";
}

/**
 * What a link's name adds under its source's heading: the name without the source in front, or nothing when it is only
 * the source.
 */
export function linkLabel({ source, name }: { source: string; name: string }): string {
  if (!name.startsWith(source)) return name;
  const rest = name.slice(source.length);
  // A longer word that merely begins like the source stays whole.
  return /^(?:$|[\s·:|-])/.test(rest) ? rest.replace(/^[\s·:|-]+/, "") : name;
}

/** "1 link", "3 links". */
export const count = (n: number, noun: string): string => `${n} ${noun}${n === 1 ? "" : "s"}`;

const LANGUAGES = new Intl.DisplayNames(["en"], {
  type: "language",
  languageDisplay: "standard",
  fallback: "none",
});

/** The language a tag stands for; one nobody has named is shown as it came. */
export function languageName(tag: string): string {
  try {
    return LANGUAGES.of(tag.replaceAll("_", "-")) ?? tag;
  } catch {
    return tag;
  }
}

/** An audio or subtitle track: its language in words and what the file calls it, else "Audio 2". Never blank. */
export function trackName(
  label: string | null | undefined,
  language: string | null | undefined,
  number: number,
  kind = "Audio",
): string {
  const known = (text?: string | null) => {
    const t = text?.trim();
    return t && t.toLowerCase() !== "und" ? t : null;
  };
  const tag = known(language);
  const words = tag && languageName(tag);
  const own = known(label);
  if (!words) return own ?? `${kind} ${number}`;
  const has = (text: string, part: string) => text.toLowerCase().includes(part.toLowerCase());
  if (!own || own.toLowerCase() === tag.toLowerCase() || has(words, own)) return words;
  return has(own, words.replace(/ \(.*/, "")) ? own : `${words} · ${own}`;
}
