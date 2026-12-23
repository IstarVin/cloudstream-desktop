/**
 * Which audio track and in-stream subtitle to start with. These repeat `Languages`, `AudioPreference` and
 * `EmbeddedSubtitlePreference` (shared/.../player/Audio.kt); keep them in step. testdata/audio-cases.json is run
 * against both.
 */

/** Code → the other codes and names it goes by. Names are matched as whole words inside labels. */
const TABLE: Record<string, string[]> = {
  en: ["eng", "english"],
  ja: ["jpn", "jp", "japanese", "nihongo"],
  zh: ["zho", "chi", "cmn", "yue", "chinese", "mandarin", "cantonese", "putonghua"],
  ko: ["kor", "korean", "hangul"],
  hi: ["hin", "hindi"],
  ta: ["tam", "tamil"],
  te: ["tel", "telugu"],
  ml: ["mal", "malayalam"],
  kn: ["kan", "kannada"],
  bn: ["ben", "bengali", "bangla"],
  mr: ["mar", "marathi"],
  pa: ["pan", "punjabi"],
  gu: ["guj", "gujarati"],
  ur: ["urd", "urdu"],
  es: ["spa", "spanish", "castilian", "latino"],
  pt: ["por", "portuguese"],
  fr: ["fre", "fra", "french"],
  de: ["ger", "deu", "german"],
  it: ["ita", "italian"],
  ru: ["rus", "russian"],
  tr: ["tur", "turkish"],
  ar: ["ara", "arabic"],
  fa: ["per", "fas", "persian", "farsi"],
  th: ["tha", "thai"],
  vi: ["vie", "vietnamese"],
  id: ["ind", "indonesian"],
  ms: ["may", "msa", "malay"],
  tl: ["fil", "tgl", "tagalog", "filipino"],
  pl: ["pol", "polish"],
  nl: ["dut", "nld", "dutch"],
  sv: ["swe", "swedish"],
  da: ["dan", "danish"],
  no: ["nor", "nob", "nno", "norwegian"],
  fi: ["fin", "finnish"],
  cs: ["cze", "ces", "czech"],
  el: ["gre", "ell", "greek"],
  he: ["heb", "iw", "hebrew"],
  hu: ["hun", "hungarian"],
  ro: ["rum", "ron", "romanian"],
  uk: ["ukr", "ukrainian"],
};

const ALIASES = new Map<string, string>(
  Object.entries(TABLE).flatMap(([code, names]) => names.map((n) => [n, code] as const)),
);
const STRONG_SHORT = new Set([
  "eng",
  "jpn",
  "kor",
  "chi",
  "zho",
  "cmn",
  "yue",
  "hin",
  "jp",
  "spa",
  "fre",
  "fra",
  "ger",
  "deu",
  "rus",
]);
const WORDS = /[\p{L}\p{N}]+/gu;
/** Ends the code in a tag or label: "en-US", "en - CC", "en (SDH)", "en.forced". */
const CODE_END = /[-_.,/|·([]/;
/** The number that tells same-language entries apart ("EN 2"). */
const COUNTER = /\s*[0-9]+$/;

/** The first word of [text] that is a language name; short or ambiguous aliases never count in a sentence. */
function fromWords(text: string): string | null {
  for (const [w] of text.matchAll(WORDS)) {
    const code = ALIASES.get(w);
    if (code && (w.length > 3 || STRONG_SHORT.has(w))) return code;
  }
  return null;
}

/** The ISO 639-1 code for a language code ("jpn", "ja-JP", "Japanese") and/or a free-text label. */
export function normalizeLanguage(code?: string | null, label?: string | null): string | null {
  const tag = code?.trim().toLowerCase();
  if (tag && tag !== "und" && tag !== "mul" && tag !== "zxx") {
    const primary = tag.split(CODE_END, 1)[0].trim().replace(COUNTER, "");
    if (primary in TABLE) return primary;
    const alias = ALIASES.get(primary);
    if (alias) return alias;
    const named = fromWords(tag);
    if (named) return named;
  }
  return label ? fromWords(label.toLowerCase()) : null;
}

/** An audio track as a player reports it. */
export interface AudioInfo {
  lang?: string | null;
  label?: string | null;
  /** The stream marks it as its default. */
  default?: boolean;
  /** Its role says main content. */
  main?: boolean;
  /** Its role says a dub. */
  dub?: boolean;
  /** A commentary or audio-description track. */
  auxiliary?: boolean;
}

const ANIME_TYPES = new Set(["anime", "animemovie", "ova"]);

const word = (words: string) => new RegExp(`(^|[^\\p{L}])(${words})([^\\p{L}]|$)`, "iu");

/** Tag words that name the country or language a title comes from. */
const ORIGIN_HINTS: [RegExp, string][] = (
  [
    ["donghua|chinese|c-?drama|mandarin|cantonese|hong kong|taiwan|mainland china", "zh"],
    ["korean|k-?drama|korea|manhwa|aeni", "ko"],
    ["japanese|j-?drama|japan|tokusatsu", "ja"],
    ["bollywood|hindi", "hi"],
    ["tollywood|telugu", "te"],
    ["kollywood|tamil", "ta"],
    ["mollywood|malayalam", "ml"],
    ["thai|thailand", "th"],
    ["turkish|turkey", "tr"],
    ["spanish|spain|latin american", "es"],
    ["french|france", "fr"],
    ["german|germany", "de"],
    ["italian|italy", "it"],
    ["russian|russia", "ru"],
    ["filipino|philippines", "tl"],
  ] as const
).map(([words, code]) => [word(words), code]);

/** Languages Asian dramas are made in; used when nothing says which. */
const ASIAN_ORIGINALS = new Set(["ko", "zh", "ja", "th", "vi", "id", "ms", "tl"]);

/** Languages that are mostly heard as dubs of foreign shows and films. */
const DUB_TARGETS = new Set([
  "hi",
  "ta",
  "te",
  "ml",
  "kn",
  "bn",
  "mr",
  "pa",
  "gu",
  "ur",
  "ru",
  "pt",
  "de",
  "tr",
  "ar",
  "id",
  "vi",
  "pl",
  "fa",
  "ms",
  "tl",
  "uk",
  "it",
]);

const ORIGINAL_LABEL = word("original|orig|vo");
const DUB_LABEL = word("dub|dubbed|dubbing|dublado|doblaje");
/** Tags that name the languages a release was dubbed into ("Hindi Dubbed", "Dual Audio Hindi"), not where it comes from. */
const DUB_TAG = word("dub|dubbed|dubbing|dublado|doblaje|dual|multi");
const AUXILIARY_LABEL =
  /commentary|audio description|descriptive|visually impaired|(^|[^\p{L}])ad([^\p{L}]|$)/iu;

/** The language a title was made in, as far as its type and tags say; null when they don't. */
export function originalLanguage(type: string | null | undefined, tags: string[]): string | null {
  for (const tag of tags) {
    if (DUB_TAG.test(tag)) continue;
    const hit = ORIGIN_HINTS.find(([re]) => re.test(tag));
    if (hit) return hit[1];
  }
  return ANIME_TYPES.has(type?.toLowerCase() ?? "") ? "ja" : null;
}

export const isAnime = (type: string | null | undefined, kind: string | null | undefined) =>
  kind === "anime" || ANIME_TYPES.has(type?.toLowerCase() ?? "");

function scoreAudio(
  t: AudioInfo,
  original: string | null,
  type: string | null | undefined,
  dubbed: boolean,
  chosen: string | null,
): number {
  const lang = normalizeLanguage(t.lang, t.label);
  const label = t.label ?? "";
  let s = 0;
  if (t.auxiliary || AUXILIARY_LABEL.test(label)) s -= 10_000;
  if (chosen && lang === chosen) s += 20_000;
  if (dubbed && lang === "en") s += 5_000;
  if (!dubbed) {
    if (ORIGINAL_LABEL.test(label)) s += 300;
    if (t.dub || DUB_LABEL.test(label)) s -= 300;
  }
  if (t.main) s += 60;
  if (t.default) s += 150;
  if (!lang) return s;
  if (!dubbed && original && lang === original) return s + 1_000;
  if (!original && type?.toLowerCase() === "asiandrama" && ASIAN_ORIGINALS.has(lang))
    return s + 700;
  if (lang === "en") return s + 400;
  if (lang === "ja" || lang === "ko" || lang === "zh") return s + 300;
  if (DUB_TARGETS.has(lang)) return s;
  return s + 150;
}

/**
 * The index of the audio track to play, or null when there is nothing to choose between: the one in the title's
 * original language, as films are meant to be heard, unless the viewer picked the dub. [chosen] is the language the
 * viewer picked by hand earlier for this title.
 */
export function pickAudio(
  tracks: AudioInfo[],
  opts: { original: string | null; type?: string | null; dubbed?: boolean; chosen?: string | null },
): number | null {
  if (tracks.length < 2) return null;
  const scores = tracks.map((t) =>
    scoreAudio(t, opts.original, opts.type, opts.dubbed ?? false, opts.chosen ?? null),
  );
  return scores.indexOf(Math.max(...scores));
}

/** An in-stream (HLS/DASH rendition or muxed) subtitle track. */
export interface EmbeddedSubInfo {
  lang?: string | null;
  label?: string | null;
  default?: boolean;
  forced?: boolean;
}

const SDH = /sdh|(^|[^\p{L}])cc([^\p{L}]|$)|hearing|caption/iu;
const SIGNS = /signs|songs|karaoke|commentary/iu;

/**
 * The index of the English in-stream track to show, or null. A full track is timed to the very file being played,
 * so it beats any side-loaded one; for a dub only a forced one (signs and songs) is wanted.
 */
export function pickEmbeddedSub(tracks: EmbeddedSubInfo[], dubbed: boolean): number | null {
  let best: number | null = null;
  let bestScore = -Infinity;
  tracks.forEach((t, i) => {
    if (normalizeLanguage(t.lang, t.label) !== "en") return;
    const label = t.label ?? "";
    if (dubbed ? !t.forced : t.forced || SIGNS.test(label)) return;
    const score = (t.default ? 100 : 0) + (SDH.test(label) ? 0 : 50) - i;
    if (score > bestScore) {
      best = i;
      bestScore = score;
    }
  });
  return best;
}
