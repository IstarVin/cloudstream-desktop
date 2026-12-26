import { describe, expect, it } from "vite-plus/test";
import type { SourceProfile } from "../types";
import {
  isUsualProfile,
  priorityLevels,
  rebaseProfile,
  setSourcePriority,
  sourceProfileChanges,
} from "./profile";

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

describe("priorityLevels", () => {
  it("puts sources that count the same on one level, best first", () => {
    const sourcePriorities = { Vidstream: 4, Mixdrop: -5, Doodstream: 4 };
    expect(priorityLevels({ sourcePriorities })).toEqual([
      { value: 4, sources: ["Doodstream", "Vidstream"], rest: false },
      { value: 1, sources: [], rest: true },
      { value: -5, sources: ["Mixdrop"], rest: false },
    ]);
  });

  it("has a source listed at the usual value beside the unlisted ones", () => {
    expect(priorityLevels({ sourcePriorities: { Vidstream: 1 } })).toEqual([
      { value: 1, sources: ["Vidstream"], rest: true },
    ]);
  });
});

describe("setSourcePriority", () => {
  const set = (base: SourceProfile, ...values: number[]) => {
    const draft = structuredClone(base);
    for (const value of values) setSourcePriority(draft, base, "Mixdrop", value);
    return sourceProfileChanges(draft, base);
  };

  it("comes to no change when a new source is back at the usual value", () => {
    expect(set(profile(), 2)).toBe(1);
    expect(set(profile(), 2, 1)).toBe(0);
  });

  it("comes to no change when a source listed at the usual value is back there", () => {
    expect(set(profile({ sourcePriorities: { Mixdrop: 1 } }), 2, 1)).toBe(0);
  });

  it("takes a source out of the profile at the usual value", () => {
    const base = profile({ sourcePriorities: { Mixdrop: 4 } });
    const draft = structuredClone(base);
    setSourcePriority(draft, base, "Mixdrop", 1);
    expect(draft.sourcePriorities).toEqual({});
  });
});

describe("isUsualProfile", () => {
  it("ignores the name and values that are written out but usual", () => {
    const usual = profile({ name: "Anime", sourcePriorities: {} });
    expect(isUsualProfile(usual)).toBe(true);
    expect(isUsualProfile({ ...usual, qualityPriorities: { 1080: 6 } })).toBe(true);
    expect(isUsualProfile({ ...usual, qualityPriorities: { 1080: 7 } })).toBe(false);
    expect(isUsualProfile({ ...usual, hideFailedSources: true })).toBe(false);
    expect(isUsualProfile(profile())).toBe(false);
  });
});
