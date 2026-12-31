<script lang="ts">
  import type { Snippet } from "svelte";
  import { episodeMeta, episodeNumber, seasonName } from "../../api";
  import { webPlayer } from "../../web-player.svelte";
  import WatchedIcon from "../WatchedIcon.svelte";

  let { header, onclose }: { header: Snippet<[Snippet]>; onclose: () => void } = $props();

  const p = webPlayer;
  const episodes = $derived(p.item?.episodes ?? []);
  const index = $derived(p.item?.index ?? -1);
  const seasons = $derived([...new Set(episodes.map((e) => e.season ?? 0))].sort((a, b) => a - b));
  /** The one picked here; until then the playing episode's, which moves on with it. */
  let picked = $state<number | null>(null);
  const season = $derived(picked ?? episodes[index]?.season ?? seasons[0] ?? 0);
  const shown = $derived(
    episodes
      .map((episode, i) => ({ episode, i }))
      .filter(({ episode }) => (episode.season ?? 0) === season),
  );
  /** A season without a single picture has its numbers where the pictures would be. */
  const pictured = $derived(shown.some(({ episode }) => !!episode.poster));
  const watched = $derived(shown.filter(({ episode }) => episode.progress?.watched).length);
  const count = $derived(
    watched
      ? `${watched} of ${shown.length} watched`
      : `${shown.length} ${shown.length === 1 ? "episode" : "episodes"}`,
  );

  let failed = $state<string[]>([]);
  let current = $state<HTMLElement | null>(null);
  $effect(() => current?.scrollIntoView({ block: "center" }));
</script>

{#snippet season_or_count()}
  {#if seasons.length > 1}
    <select aria-label="Season" value={season} onchange={(e) => (picked = +e.currentTarget.value)}>
      {#each seasons as n (n)}
        <option value={n}>{seasonName(p.item?.details.seasons ?? [], n)}</option>
      {/each}
    </select>
  {:else}
    <span class="count">{count}</span>
  {/if}
{/snippet}

{@render header(season_or_count)}
<!-- A list of its own for each season, so that another one starts at its top. -->
{#key season}
  <div class="body" tabindex="-1">
    {#each shown as { episode: e, i } (e.data)}
      {@const now = i === index}
      {@const prog = e.progress}
      {@const number = episodeNumber(e, i)}
      {@const meta = episodeMeta(e, !now)}
      <button
        class={["ep", { on: now, watched: prog?.watched }]}
        aria-current={now ? "true" : undefined}
        onclick={() => {
          p.episodeAt(i);
          onclose();
        }}
        {@attach (el) => {
          if (now) current = el;
        }}
      >
        {#if pictured}
          <span class="thumb">
            {#if e.poster && !failed.includes(e.poster)}
              <img
                src={e.poster}
                alt=""
                loading="lazy"
                referrerpolicy="no-referrer"
                onerror={() => failed.push(e.poster!)}
              />
              <span class="number">{number}</span>
            {:else}
              <span class="blank">{number}</span>
            {/if}
            {#if prog?.watched}<span class="tick"><WatchedIcon size={16} /></span>{/if}
            {#if prog && !prog.watched && prog.duration > 0 && prog.position > 0}
              <span class="bar"
                ><span style:width="{Math.min(100, (prog.position / prog.duration) * 100)}%"
                ></span></span
              >
            {/if}
          </span>
        {:else}
          <span class="lone">{number}</span>
        {/if}
        <span class="words">
          <span class="name">{e.name || `Episode ${number}`}</span>
          {#if now || meta}
            <span class="meta"
              >{#if now}<b>Playing</b>{meta ? " · " : ""}{/if}{meta}</span
            >
          {/if}
          {#if e.description}<span class="plot">{e.description}</span>{/if}
          {#if !pictured && prog && !prog.watched && prog.duration > 0 && prog.position > 0}
            <span class="bar line"
              ><span style:width="{Math.min(100, (prog.position / prog.duration) * 100)}%"
              ></span></span
            >
          {/if}
        </span>
      </button>
    {/each}
  </div>
{/key}

<style>
  .count {
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  select {
    min-width: 0;
    max-width: 55%;
    min-height: 40px;
    color: var(--text);
    font-weight: 600;
  }
  .body {
    overflow-y: auto;
    padding: 0 8px 8px;
    flex: 1 1 auto;
  }
  .body:focus {
    outline: none;
  }
  .ep {
    width: 100%;
    display: flex;
    align-items: flex-start;
    gap: 12px;
    padding: 10px 12px;
    border-radius: var(--radius-item);
    text-align: left;
    transition: background-color 150ms ease;
  }
  .ep:hover {
    background: var(--surface-2);
  }
  .ep.on {
    background: var(--selected);
  }
  .thumb {
    position: relative;
    flex: none;
    width: 144px;
    aspect-ratio: 16 / 9;
    overflow: hidden;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
  }
  .ep:hover .thumb,
  .ep.on .thumb {
    background: var(--surface-3);
  }
  /* The ring goes over the picture. */
  .ep.on .thumb::after {
    content: "";
    position: absolute;
    inset: 0;
    border: 2px solid var(--accent);
    border-radius: inherit;
  }
  img {
    display: block;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .watched img {
    opacity: 0.55;
  }
  .number {
    position: absolute;
    left: 6px;
    bottom: 8px;
    padding: 0 6px;
    border-radius: 6px;
    background: rgb(0 0 0 / 0.6);
    color: var(--on-image);
    font-size: var(--fs-xs);
    font-weight: 600;
    line-height: 18px;
  }
  .blank,
  .lone {
    color: var(--muted);
    font-size: var(--fs-title-lg);
    font-weight: 600;
  }
  .blank {
    display: grid;
    place-items: center;
    height: 100%;
  }
  .lone {
    flex: none;
    min-width: 32px;
    text-align: center;
  }
  .tick {
    position: absolute;
    top: 4px;
    right: 4px;
    display: grid;
    padding: 2px;
    border-radius: 50%;
    background: rgb(0 0 0 / 0.6);
    color: var(--on-image);
  }
  .words {
    display: flex;
    flex: 1;
    flex-direction: column;
    gap: 3px;
    min-width: 0;
  }
  .name,
  .plot {
    display: -webkit-box;
    overflow: hidden;
    overflow-wrap: anywhere;
    -webkit-box-orient: vertical;
  }
  .name {
    font-weight: 600;
    line-height: 19px;
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
  .watched .name {
    color: var(--muted);
  }
  .meta,
  .plot {
    color: var(--muted);
    font-size: var(--fs-sm);
    line-height: 17px;
  }
  .meta b {
    color: var(--accent);
    font-weight: 600;
  }
  .plot {
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
  /* The one being watched has room to say what it is about, except in a low window. */
  @media (min-height: 480px) {
    .on .plot {
      -webkit-line-clamp: 4;
      line-clamp: 4;
    }
  }
  .bar {
    position: absolute;
    right: 0;
    bottom: 0;
    left: 0;
    height: 3px;
    background: rgb(255 255 255 / 0.3);
  }
  .bar span {
    display: block;
    height: 100%;
    background: var(--accent);
  }
  .bar.line {
    position: static;
    display: block;
    width: 120px;
    margin-top: 2px;
    border-radius: 2px;
    overflow: hidden;
  }
  @media (max-width: 439px) {
    .thumb {
      width: 112px;
    }
  }
</style>
