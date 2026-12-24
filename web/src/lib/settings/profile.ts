import { QUALITIES } from "../ranking";
import type { SourceProfile } from "../types";

type Priorities = Record<string, number>;

/** How many values of [draft] differ from [base], the saved profile it started from. */
export function sourceProfileChanges(draft: SourceProfile, base: SourceProfile): number {
  const differing = (a: Priorities, b: Priorities) =>
    [...new Set([...Object.keys(a), ...Object.keys(b)])].filter((k) => a[k] !== b[k]).length;
  return (
    Number(draft.name.trim() !== base.name) +
    Number(draft.hideFailedSources !== base.hideFailedSources) +
    Number(draft.hideNegativeSources !== base.hideNegativeSources) +
    differing(draft.keywordPriorities, base.keywordPriorities ?? {}) +
    differing(draft.sourcePriorities, base.sourcePriorities) +
    QUALITIES.filter(
      (q) =>
        (draft.qualityPriorities[q.value] ?? q.priority) !==
        (base.qualityPriorities[q.value] ?? q.priority),
    ).length
  );
}

/**
 * [draft], which started from [base], on top of the profile as it is [saved] now: only what was edited differs from it,
 * so saving doesn't undo what another device has changed meanwhile.
 */
export function rebaseProfile(
  draft: SourceProfile,
  base: SourceProfile,
  saved: SourceProfile,
): SourceProfile {
  const pick = <T>(edited: T, before: T, now: T) => (edited === before ? now : edited);
  const merge = (edited: Priorities, before: Priorities = {}, now: Priorities = {}): Priorities => {
    const merged: Priorities = {};
    for (const key of new Set([...Object.keys(now), ...Object.keys(edited)])) {
      const value = pick<number | undefined>(edited[key], before[key], now[key]);
      if (value !== undefined) merged[key] = value;
    }
    return merged;
  };
  return {
    ...saved,
    name: pick(draft.name, base.name, saved.name),
    sourcePriorities: merge(draft.sourcePriorities, base.sourcePriorities, saved.sourcePriorities),
    qualityPriorities: merge(
      draft.qualityPriorities,
      base.qualityPriorities,
      saved.qualityPriorities,
    ),
    keywordPriorities: merge(
      draft.keywordPriorities,
      base.keywordPriorities,
      saved.keywordPriorities,
    ),
    hideFailedSources: pick(
      draft.hideFailedSources,
      base.hideFailedSources,
      saved.hideFailedSources,
    ),
    hideNegativeSources: pick(
      draft.hideNegativeSources,
      base.hideNegativeSources,
      saved.hideNegativeSources,
    ),
  };
}
