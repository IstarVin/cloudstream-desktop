import { describe, expect, it } from "vite-plus/test";
import shared from "../../../../testdata/audio-cases.json";
import {
  normalizeLanguage,
  originalLanguage,
  pickAudio,
  pickEmbeddedSub,
  type AudioInfo,
} from "./audio";

// The Kotlin tests read the same file (shared/src/test/kotlin/desktop/AudioPreferenceTest.kt).
describe("languages", () => {
  for (const c of shared.languages)
    it(`${c.code} ${"label" in c ? c.label : ""}`, () => {
      expect(normalizeLanguage(c.code, "label" in c ? c.label : null)).toBe(c.expected);
    });
});

describe("original language", () => {
  for (const c of shared.original)
    it(c.name, () => expect(originalLanguage(c.type, c.tags)).toBe(c.expected));
});

describe("pickAudio", () => {
  for (const c of shared.audio)
    it(c.name, () => {
      const dubbed = "dubbed" in c && c.dubbed === true;
      const chosen = "chosen" in c ? (c.chosen as string) : null;
      expect(
        pickAudio(c.tracks as AudioInfo[], {
          original: originalLanguage(c.type, c.tags),
          type: c.type,
          dubbed,
          chosen,
        }),
      ).toBe(c.expected);
    });
});

describe("pickEmbeddedSub", () => {
  for (const c of shared.embeddedSubs)
    it(c.name, () => expect(pickEmbeddedSub(c.tracks, c.dubbed)).toBe(c.expected));
});
