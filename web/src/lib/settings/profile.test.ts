import { describe, expect, it } from "vite-plus/test";
import type { SourceProfile } from "../types";
import { rebaseProfile, sourceProfileChanges } from "./profile";

const profile = (over: Partial<SourceProfile> = {}): SourceProfile => ({
  id: 1,
  name: "Default",
  sourcePriorities: { Vidstream: 3 },
  qualityPriorities: {},
  keywordPriorities: {},
  hideFailedSources: false,
  hideNegativeSources: false,
  ...over,
});

describe("sourceProfileChanges", () => {
  it("counts each value that differs once", () => {
    expect(sourceProfileChanges(profile(), profile())).toBe(0);
    expect(
      sourceProfileChanges(
        profile({
          name: "Anime",
          sourcePriorities: { Vidstream: 4, Doodstream: 1 },
          keywordPriorities: { x265: 5 },
          hideFailedSources: true,
        }),
        profile(),
      ),
    ).toBe(5);
  });

  it("ignores a quality set back to its default", () => {
    const draft = profile({ qualityPriorities: { 1080: 99 } });
    expect(sourceProfileChanges(draft, profile())).toBe(1);
    expect(sourceProfileChanges(profile({ qualityPriorities: { 1080: 6 } }), profile())).toBe(0);
  });
});

describe("rebaseProfile", () => {
  const saved = profile({
    name: "Renamed elsewhere",
    sourcePriorities: { Vidstream: 9, Doodstream: 2 },
    qualityPriorities: { 1080: 77 },
    hideNegativeSources: true,
  });

  it("follows the saved profile where nothing was edited", () => {
    expect(rebaseProfile(profile(), profile(), saved)).toEqual(saved);
  });

  it("keeps the edits and takes everything else", () => {
    const draft = profile({
      sourcePriorities: { Vidstream: 3, Mixdrop: 5 },
      hideFailedSources: true,
    });
    const rebased = rebaseProfile(draft, profile(), saved);
    expect(rebased).toEqual({
      ...saved,
      sourcePriorities: { Vidstream: 9, Doodstream: 2, Mixdrop: 5 },
      hideFailedSources: true,
    });
    expect(sourceProfileChanges(rebased, saved)).toBe(2);
  });

  it("keeps a source that was put back to normal out of the profile", () => {
    const draft = profile({ sourcePriorities: {} });
    expect(rebaseProfile(draft, profile(), saved).sourcePriorities).toEqual({ Doodstream: 2 });
  });
});
