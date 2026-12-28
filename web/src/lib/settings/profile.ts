import { AUTO_PLAY_PRIORITY, autoPlayPriority } from "../player/rules";
import { QUALITIES } from "../ranking";
import type { SourceProfile } from "../types";

type Priorities = Record<string, number>;

/** What a source counts as when the profile doesn't list it. */
export const USUAL_SOURCE = 1;

/** Sources that count the same, so that they share a row in the table of what plays first. */
export interface PriorityLevel {
  value: number;
  sources: string[];
  /** Every source the profile doesn't list is on this level too. */
  rest: boolean;
}

/** The profile's sources by what they count as, best first. The level of the unlisted sources is always there. */
export function priorityLevels(profile: Pick<SourceProfile, "sourcePriorities">): PriorityLevel[] {
  const by = new Map<number, string[]>([[USUAL_SOURCE, []]]);
  for (const [name, value] of Object.entries(profile.sourcePriorities))
    by.set(value, [...(by.get(value) ?? []), name]);
  return [...by]
    .sort(([a], [b]) => b - a)
    .map(([value, sources]) => ({
      value,
      sources: sources.sort((a, b) => a.localeCompare(b)),
      rest: value === USUAL_SOURCE,
    }));
}

/** [name] at [value] in [draft]. Back at the usual value it leaves the profile, unless [base] has it listed at that. */
export function setSourcePriority(
  draft: SourceProfile,
  base: SourceProfile,
  name: string,
  value: number,
) {
  if (value === USUAL_SOURCE && base.sourcePriorities[name] !== USUAL_SOURCE)
    delete draft.sourcePriorities[name];
  else draft.sourcePriorities[name] = value;
}

/** Whether the profile has nothing but usual values, whatever its name. */
export const isUsualProfile = (p: SourceProfile): boolean =>
  !p.hideFailedSources &&
  !p.hideNegativeSources &&
  autoPlayPriority(p) === AUTO_PLAY_PRIORITY &&
  !Object.keys(p.sourcePriorities).length &&
  !Object.keys(p.keywordPriorities ?? {}).length &&
  QUALITIES.every((q) => (p.qualityPriorities[q.value] ?? q.priority) === q.priority);

/** The profile's entries: all of it but which profile it is and what it is called. */
export const entriesOf = ({
  id: _id,
  name: _name,
  ...entries
}: SourceProfile): Omit<SourceProfile, "id" | "name"> => ({
  ...entries,
  sourcePriorities: { ...entries.sourcePriorities },
  qualityPriorities: { ...entries.qualityPriorities },
  keywordPriorities: { ...entries.keywordPriorities },
  // Spelled out, or it wouldn't replace another one.
  autoPlayPriority: autoPlayPriority(entries),
});

/** The most profiles the server keeps (`SourceProfile.MAX_COUNT`). */
export const MAX_PROFILES = 20;

/** A new profile to add to [profiles], with the usual priorities (`SourceProfile.new`). */
export function newProfile(profiles: SourceProfile[]): SourceProfile {
  const id = Math.max(0, ...profiles.map((p) => p.id)) + 1;
  return {
    id,
    name: `Profile ${id}`,
    sourcePriorities: {},
    qualityPriorities: {},
    keywordPriorities: {},
    hideFailedSources: false,
    hideNegativeSources: false,
  };
}

/** How many values of [draft] differ from [base], the saved profile it started from. */
export function sourceProfileChanges(draft: SourceProfile, base: SourceProfile): number {
  const differing = (a: Priorities, b: Priorities) =>
    [...new Set([...Object.keys(a), ...Object.keys(b)])].filter((k) => a[k] !== b[k]).length;
  return (
    Number(draft.name.trim() !== base.name) +
    Number(draft.hideFailedSources !== base.hideFailedSources) +
    Number(draft.hideNegativeSources !== base.hideNegativeSources) +
    Number(autoPlayPriority(draft) !== autoPlayPriority(base)) +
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
    autoPlayPriority: pick(
      autoPlayPriority(draft),
      autoPlayPriority(base),
      autoPlayPriority(saved),
    ),
  };
}
