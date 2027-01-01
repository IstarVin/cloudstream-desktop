import type { QueryClient } from "@tanstack/svelte-query";
import type { LocalKind, LocalSort, LocalTitle } from "./types";

/** The source made of files on the server; plugins can't take its name. */
export const LOCAL_SOURCE = "Local";

export const LOCAL_KEY = ["local"];
export const LOCAL_TITLES_KEY = ["local-titles"];

/** What shows the library's titles and sections, and is out of date once they change. */
const SHOWS_LIBRARY = new Set<unknown>(["providers", "home-sections", "home-pages", "details"]);

export function refreshLibrary(client: QueryClient) {
  void client.invalidateQueries({ queryKey: LOCAL_TITLES_KEY });
  void client.invalidateQueries({ predicate: (query) => SHOWS_LIBRARY.has(query.queryKey[0]) });
}

export const LOCAL_KINDS: { value: LocalKind; label: string }[] = [
  { value: "auto", label: "Movies and shows" },
  { value: "movies", label: "Movies only" },
  { value: "shows", label: "Shows only" },
  { value: "other", label: "Other videos" },
];

export const LOCAL_SORTS: { value: LocalSort; label: string }[] = [
  { value: "added", label: "Newest first" },
  { value: "name", label: "By name" },
  { value: "year", label: "By year" },
];

/** Languages TMDB has a good deal in, each in its own words. */
const LANGUAGES = [
  "ar-SA",
  "cs-CZ",
  "da-DK",
  "de-DE",
  "el-GR",
  "en-US",
  "es-ES",
  "es-MX",
  "fi-FI",
  "fr-FR",
  "he-IL",
  "hi-IN",
  "hu-HU",
  "id-ID",
  "it-IT",
  "ja-JP",
  "ko-KR",
  "nl-NL",
  "no-NO",
  "pl-PL",
  "pt-BR",
  "pt-PT",
  "ro-RO",
  "ru-RU",
  "sv-SE",
  "th-TH",
  "tl-PH",
  "tr-TR",
  "uk-UA",
  "vi-VN",
  "zh-CN",
  "zh-TW",
];

/** The choices, with the one that is set even when it isn't among them. */
export function languageOptions(current: string) {
  const names = new Intl.DisplayNames(["en"], { type: "language" });
  const name = (code: string) => {
    try {
      return names.of(code) ?? code;
    } catch {
      return code;
    }
  };
  return (LANGUAGES.includes(current) ? LANGUAGES : [current, ...LANGUAGES])
    .map((value) => ({ value, label: name(value) }))
    .toSorted((a, b) => a.label.localeCompare(b.label));
}

const plain = (text: string) => text.toLocaleLowerCase().normalize("NFKD").replace(/\p{M}/gu, "");

/** The titles that have [query] in their name, in TMDB's name for them or in their file's. */
export function findTitles(titles: LocalTitle[], query: string): LocalTitle[] {
  const wanted = plain(query.trim());
  if (!wanted) return titles;
  return titles.filter((t) =>
    [t.name, t.found?.name ?? "", t.file].some((text) => plain(text).includes(wanted)),
  );
}

/** [ids] with the one at [from] moved by [by] places; the same list when it can't go further. */
export function moved(ids: number[], from: number, by: number): number[] {
  const to = from + by;
  if (from < 0 || to < 0 || to >= ids.length) return ids;
  const next = [...ids];
  next.splice(to, 0, ...next.splice(from, 1));
  return next;
}
