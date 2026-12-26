<script lang="ts">
  import { AUTO_PLAY_PRIORITY } from "#lib/player/rules";
  import { QUALITIES } from "#lib/ranking";
  import { priorityLevels, type PriorityLevel } from "#lib/settings/profile";
  import type { SourceProfile } from "#lib/types";

  // What a profile's numbers come to: the total of each source with each quality. The highest plays first.
  let {
    profile,
    autoplay,
    onfold,
  }: {
    profile: SourceProfile;
    autoplay: boolean;
    /** Rows were shown or folded away by hand. */
    onfold?: () => void;
  } = $props();

  /** The qualities most links have, best first; `wide` ones only where there is room. */
  const COLUMNS = [
    { value: 2160, label: "4K" },
    { value: 1440, label: "1440p", wide: true },
    { value: 1080, label: "1080p" },
    { value: 720, label: "720p" },
    { value: 480, label: "480p" },
    { value: 400, label: "Auto" },
  ];
  /** How many levels show before the ones in the middle are folded away. */
  const ROWS = 5;

  const levels = $derived(priorityLevels(profile));
  let all = $state(false);
  /** The best, the unlisted sources and the worst say the most. */
  const rows = $derived.by(() => {
    if (all || levels.length <= ROWS) return levels;
    const kept = new Set([levels.find((l) => l.rest), levels.at(-1)]);
    for (const level of levels) if (kept.size < ROWS) kept.add(level);
    return levels.filter((l) => kept.has(l));
  });

  const quality = (value: number) =>
    profile.qualityPriorities[value] ?? QUALITIES.find((q) => q.value === value)?.priority ?? 0;
  const name = ({ sources, rest }: PriorityLevel) =>
    !rest ? sources[0] : levels.length > 1 || sources.length ? "Any other source" : "Any source";
  const more = ({ sources, rest }: PriorityLevel) => (rest ? 0 : sources.length - 1);
  const minus = (n: number) => String(n).replace("-", "−");
</script>

<div class="table">
  <table>
    <thead>
      <tr>
        <td></td>
        {#each COLUMNS as c (c.value)}<th scope="col" class={{ wide: c.wide }}>{c.label}</th>{/each}
      </tr>
    </thead>
    <tbody>
      {#each rows as level (level.value)}
        <tr>
          <th scope="row" title={level.sources.length > 1 ? level.sources.join(", ") : undefined}>
            <span class="name">{name(level)}</span>
            {#if more(level)}<span class="more">and {more(level)} more</span>{/if}
          </th>
          {#each COLUMNS as c (c.value)}
            {@const total = level.value + quality(c.value)}
            {@const hidden = total < 0 && profile.hideNegativeSources}
            <td class={{ wide: c.wide }}>
              <span
                class={[
                  "total",
                  { now: autoplay && total >= AUTO_PLAY_PRIORITY, below: total < 0 },
                ]}
                >{#if hidden}<s>{minus(total)}</s><span class="sr-only">, hidden</span
                  >{:else}{minus(total)}{/if}</span
              >
            </td>
          {/each}
        </tr>
      {/each}
    </tbody>
  </table>
  {#if levels.length > ROWS}
    <button
      type="button"
      class="link-btn"
      aria-expanded={all}
      onclick={() => {
        all = !all;
        onfold?.();
      }}>{all ? "Show fewer" : `Show ${levels.length - ROWS} more`}</button
    >
  {/if}
  {#if autoplay}
    <p class="legend">
      <span class="total now" aria-hidden="true">{AUTO_PLAY_PRIORITY}</span>
      or more starts auto-play right away
    </p>
  {/if}
</div>

<style>
  .table {
    padding: 8px 16px 14px;
  }
  table {
    width: 100%;
    border-collapse: collapse;
    table-layout: fixed;
  }
  th,
  td {
    padding: 2px 0;
    font-weight: 500;
    text-align: center;
  }
  tr > :first-child {
    width: 34%;
    padding-right: 8px;
    text-align: left;
  }
  thead th {
    height: 36px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  tbody tr {
    height: 44px;
  }
  .name {
    display: -webkit-box;
    overflow: hidden;
    font-size: var(--fs-body);
    line-height: 18px;
    overflow-wrap: anywhere;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
  .more {
    display: block;
    color: var(--muted);
    font-size: var(--fs-sm);
    font-weight: 400;
    line-height: 16px;
  }
  .total {
    display: inline-grid;
    place-items: center;
    min-width: 40px;
    min-height: 32px;
    padding-inline: 6px;
    border-radius: var(--radius-sm);
    color: var(--muted);
    font-size: var(--fs-body);
    font-variant-numeric: tabular-nums;
    transition:
      background-color 150ms,
      color 150ms;
  }
  .now {
    background: var(--accent-soft);
    color: var(--accent);
    font-weight: 600;
  }
  .below {
    color: var(--danger);
  }
  .legend {
    display: flex;
    align-items: center;
    gap: 8px;
    margin: 10px 0 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .legend .total {
    min-width: 32px;
    min-height: 24px;
    font-size: var(--fs-body-sm);
  }
  @container (max-width: 520px) {
    .wide {
      display: none;
    }
    thead th {
      font-size: var(--fs-sm);
    }
    .total {
      min-width: 32px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .total {
      transition: none;
    }
  }
</style>
