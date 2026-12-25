<script lang="ts">
  import {
    ArrowRight,
    Check,
    ChevronLeft,
    ChevronRight,
    CircleCheck,
    Clock3,
    Download,
    Play,
    Search,
    Volume1,
  } from "@lucide/svelte";
  import { tick, untrack, type Snippet } from "svelte";
  import { formatTime } from "../api";
  import { downloads } from "../downloads.svelte";
  import { ScrollRow } from "../scroll-row.svelte";
  import { offersFind, offersJump, showsCards } from "../title-rules";
  import type { Details, Episode } from "../types";
  import ConfirmDialog from "./ConfirmDialog.svelte";
  import DownloadButton from "./DownloadButton.svelte";
  import EpisodeCard from "./EpisodeCard.svelte";
  import ScrollArrows from "./ScrollArrows.svelte";

  let {
    episodes,
    seasons,
    nextEpisode,
    onplay,
    onwatched,
    isPlaying,
    audio,
    downloadFrom,
    background,
    version,
    fresh,
  }: {
    episodes: Episode[];
    seasons: Details["seasons"];
    nextEpisode?: Episode;
    onplay: (episode: Episode, index: number) => void;
    onwatched: (episode: Episode) => void;
    isPlaying: (data: string) => boolean;
    audio?: Snippet<[resetFilters: () => void]>;
    /** The title to download episodes from, when the server can download; no download buttons without it. */
    downloadFrom?: { provider: string; url: string };
    /** The title's picture, for cards of episodes without one. */
    background: string | null;
    /** The audio version on screen. */
    version: string | null;
    /** The episodes are this visit's own answer rather than a cached one. */
    fresh: boolean;
  } = $props();

  const PAGE_SIZE = 20;
  const uid = $props.id();
  let selectedSeason = $state<number | null>(null);
  let search = $state("");
  let navigation = $state<{ scope: string; page: number } | null>(null);
  let section: HTMLElement;

  const seasonNumbers = $derived(
    [...new Set(episodes.map((e) => e.season ?? 0))].sort((a, b) => a - b),
  );
  const lastPlayed = $derived(
    episodes.reduce<Episode | undefined>((latest, episode) => {
      if (!episode.progress || episode.progress.position <= 0) return latest;
      return !latest || episode.progress.updated > (latest.progress?.updated ?? 0)
        ? episode
        : latest;
    }, undefined),
  );
  const activeSeason = $derived(
    selectedSeason != null && seasonNumbers.includes(selectedSeason)
      ? selectedSeason
      : lastPlayed
        ? (lastPlayed.season ?? 0)
        : (nextEpisode?.season ?? seasonNumbers[0] ?? 0),
  );
  // Carry the original index through filters so unnumbered episodes keep their labels.
  const inSeason = $derived(
    episodes
      .map((episode, index) => ({ episode, index }))
      .filter(({ episode }) => (episode.season ?? 0) === activeSeason),
  );
  const hasArtwork = $derived(inSeason.some(({ episode }) => !!episode.poster));
  const cards = $derived(showsCards(inSeason.map(({ episode }) => episode)));
  const canFind = $derived(offersFind(episodes.length));
  const canJump = $derived(!!nextEpisode && offersJump(episodes.length));
  const query = $derived(canFind ? search.trim().toLocaleLowerCase() : "");
  const filtered = $derived(
    inSeason.filter(
      ({ episode, index }) =>
        !query ||
        `${episode.episode ?? index + 1} ${episode.name ?? ""}`.toLocaleLowerCase().includes(query),
    ),
  );
  const watched = $derived(inSeason.filter(({ episode }) => episode.progress?.watched).length);
  const pageCount = $derived(Math.max(1, Math.ceil(filtered.length / PAGE_SIZE)));
  const lastPlayedIndex = $derived(
    filtered.findIndex(({ episode }) => episode.data === lastPlayed?.data),
  );
  const scope = $derived(JSON.stringify([activeSeason, query]));
  const currentPage = $derived(
    Math.min(
      pageCount,
      navigation?.scope === scope
        ? navigation.page
        : !query && lastPlayedIndex >= 0
          ? Math.floor(lastPlayedIndex / PAGE_SIZE) + 1
          : 1,
    ),
  );
  const offset = $derived((currentPage - 1) * PAGE_SIZE);
  const visible = $derived(filtered.slice(offset, offset + PAGE_SIZE));
  const ranges = $derived(
    Array.from({ length: pageCount }, (_, i) => ({
      page: i + 1,
      start: i * PAGE_SIZE + 1,
      end: Math.min((i + 1) * PAGE_SIZE, filtered.length),
    })),
  );

  // Episodes of the selected season still to queue; the search box narrows the list, not what "download" covers.
  const toDownload = $derived(
    downloadFrom
      ? inSeason.filter(({ episode }) =>
          downloads.needsDownload(downloadFrom.provider, episode.data),
        )
      : [],
  );

  /** "2 failed and 1 paused" when the episodes not queued are stuck rather than done. */
  const held = $derived(
    downloadFrom
      ? downloads.heldText(
          downloadFrom.provider,
          inSeason.map(({ episode }) => episode.data),
        )
      : "",
  );

  /** The queuing progress, when it is this title's. */
  const queuing = $derived(
    downloads.progress?.provider === downloadFrom?.provider &&
      downloads.progress?.url === downloadFrom?.url
      ? downloads.progress
      : null,
  );

  /** What "Download all" is asking about; a long series can be more than a thousand downloads. */
  let asking = $state<{
    from: { provider: string; url: string };
    data: string[];
    season: string | null;
  } | null>(null);
  const askedCount = $derived(
    asking ? `${asking.data.length} episode${asking.data.length === 1 ? "" : "s"}` : "",
  );

  function askDownload() {
    if (!downloadFrom || !toDownload.length) return;
    asking = {
      from: downloadFrom,
      data: toDownload.map(({ episode }) => episode.data),
      season: seasonNumbers.length > 1 ? seasonName(activeSeason) : null,
    };
  }

  function downloadAsked() {
    const a = asking;
    asking = null;
    if (a) void downloads.startMany(a.from, a.data);
  }

  function seasonName(n: number) {
    const season = seasons.find((s) => s.season === n);
    return season?.name ?? (n === 0 ? "Episodes" : `Season ${season?.displaySeason ?? n}`);
  }

  let track = $state<HTMLElement | null>(null);
  const row = new ScrollRow();
  /** The card the row was last opened at, and where that left it, which tells whether the viewer has scrolled it. */
  let opened = { index: 0, left: 0 };

  /** A search starts at its first match; otherwise the next episode, or the start when it isn't in this season. */
  const openingIndex = () =>
    query
      ? 0
      : Math.max(
          0,
          filtered.findIndex(({ episode }) => episode.data === nextEpisode?.data),
        );

  function openRow(element: HTMLElement, index: number) {
    const first = element.children[0] as HTMLElement | undefined;
    const card = element.children[index] as HTMLElement | undefined;
    element.scrollTo({
      left: first && card ? card.offsetLeft - first.offsetLeft : 0,
      behavior: "instant",
    });
    opened = { index, left: element.scrollLeft };
  }

  // The row of cards opens at the next episode, and again for another season, audio version or search. Marking and
  // playing move the next episode too, which must not move the row.
  const opening = $derived(JSON.stringify([activeSeason, version, query]));
  $effect(() => {
    void opening;
    if (track) untrack(() => openRow(track!, openingIndex()));
  });

  /** The visit's own answer has come, or the viewer has marked an episode: nothing moves the row by itself any more. */
  let settled = false;

  function mark(episode: Episode) {
    settled = true;
    onwatched(episode);
  }

  // The visit's own answer can name another next episode than the cached one did; it moves only a row left alone.
  $effect(() => {
    if (!fresh || settled) return;
    settled = true;
    untrack(() => {
      if (!track || Math.abs(track.scrollLeft - opened.left) > 2) return;
      const index = openingIndex();
      if (index !== opened.index) openRow(track, index);
    });
  });

  // Over cards there is often nothing to say, and then only arrows, where the row scrolls, keep the line.
  const quiet = $derived(cards && !query && !canJump);
  const scrolls = $derived(row.canBack || row.canForward);

  async function goToPage(value: number, fromBottom = false) {
    navigation = { scope, page: Math.max(1, Math.min(pageCount, value)) };
    if (fromBottom) {
      await tick();
      section.scrollIntoView({ block: "start" });
      section.focus({ preventScroll: true });
    }
  }

  async function findNext() {
    if (!nextEpisode) return;
    selectedSeason = nextEpisode.season ?? 0;
    search = "";
    const index = episodes
      .filter((e) => (e.season ?? 0) === selectedSeason)
      .findIndex((e) => e.data === nextEpisode.data);
    navigation = {
      scope: JSON.stringify([selectedSeason, ""]),
      page: Math.floor(Math.max(0, index) / PAGE_SIZE) + 1,
    };
    await tick();
    const target = section.querySelector<HTMLButtonElement>("[data-next-episode]");
    target?.scrollIntoView({ block: "center", inline: cards ? "start" : "nearest" });
    target?.focus({ preventScroll: true });
  }

  function resetFilters() {
    selectedSeason = null;
    search = "";
    navigation = null;
  }
</script>

{#snippet pagination(bottom = false)}
  <nav class="pagination" aria-label={bottom ? "Episode pages, bottom" : "Episode pages"}>
    <button
      class="page-button"
      aria-label="Previous episode page"
      disabled={currentPage === 1}
      onclick={() => goToPage(currentPage - 1, bottom)}
    >
      <ChevronLeft size={18} strokeWidth={1.8} aria-hidden="true" />
    </button>
    <label class="range-picker">
      <span class="sr-only">Episode range</span>
      <select
        aria-label="Episode range"
        value={currentPage}
        onchange={(e) => goToPage(Number(e.currentTarget.value), bottom)}
      >
        {#each ranges as range (range.page)}<option value={range.page}
            >{range.start}–{range.end}</option
          >{/each}
      </select>
    </label>
    <span class="page-total">of {filtered.length}</span>
    <button
      class="page-button"
      aria-label="Next episode page"
      disabled={currentPage === pageCount}
      onclick={() => goToPage(currentPage + 1, bottom)}
    >
      <ChevronRight size={18} strokeWidth={1.8} aria-hidden="true" />
    </button>
  </nav>
{/snippet}

<section class="episode-browser" aria-labelledby="{uid}-heading" bind:this={section} tabindex="-1">
  <div class="episode-heading">
    <div>
      <h2 class="shelf-title" id="{uid}-heading">Episodes</h2>
      <p>
        {#if queuing}
          Queuing {queuing.done}/{queuing.total}…
          <button
            class="link-btn stop-queuing"
            onclick={() => downloads.stopQueuing()}
            aria-label="Cancel queuing">Cancel</button
          >
        {:else}
          {inSeason.length}
          {inSeason.length === 1 ? "episode" : "episodes"}{watched
            ? ` · ${watched} watched`
            : ""}{seasonNumbers.length > 1 && seasonName(activeSeason) !== "Episodes"
            ? ` in ${seasonName(activeSeason)}`
            : ""}
        {/if}
      </p>
    </div>
    <div class="episode-tools">
      {#if downloadFrom}
        {@const what = seasonNumbers.length > 1 ? "Download season" : "Download all"}
        <button
          class="download-all"
          onclick={askDownload}
          disabled={!downloads.available || !toDownload.length || downloads.bulkBusy}
          aria-busy={!!queuing}
          aria-label={what}
          title={!downloads.available
            ? downloads.unavailableReason
            : toDownload.length
              ? `Download ${toDownload.length} episode${toDownload.length === 1 ? "" : "s"} on the server`
              : held
                ? `Nothing new to queue: ${held}. Retry or resume them in Downloads`
                : "Everything here is already downloaded or queued"}
        >
          <Download size={17} strokeWidth={1.8} aria-hidden="true" />
          <span>{what}</span>
        </button>
      {/if}
      {#if audio}{@render audio(resetFilters)}{/if}
    </div>
  </div>

  {#if seasonNumbers.length > 1 || canFind}
    <div class="toolbar">
      {#if seasonNumbers.length > 1}
        <label class="season-picker">
          <span class="sr-only">Season</span>
          <select
            aria-label="Season"
            value={activeSeason}
            onchange={(e) => {
              selectedSeason = Number(e.currentTarget.value);
              navigation = {
                scope: JSON.stringify([selectedSeason, query]),
                page: 1,
              };
            }}
          >
            {#each seasonNumbers as n (n)}<option value={n}>{seasonName(n)}</option>{/each}
          </select>
        </label>
      {/if}
      {#if canFind}
        <div class="episode-search">
          <Search size={17} strokeWidth={1.8} aria-hidden="true" />
          <input
            type="search"
            aria-label={seasonNumbers.length > 1
              ? `Find an episode in ${seasonName(activeSeason)}`
              : "Find an episode"}
            placeholder={seasonNumbers.length > 1 ? "Search this season" : "Find by name or number"}
            enterkeyhint="search"
            bind:value={search}
          />
        </div>
      {/if}
    </div>
  {/if}

  <div class={["list-heading", { cards, quiet, bare: quiet && !scrolls }]}>
    <!-- The season picker already names a season, the heading says "Episodes", and each card has its season's number. -->
    <span class="list-label" aria-live="polite"
      >{query
        ? `${filtered.length} matching episode${filtered.length === 1 ? "" : "s"}`
        : cards || seasonNumbers.length > 1 || activeSeason === 0
          ? ""
          : seasonName(activeSeason)}</span
    >
    {#if filtered.length > PAGE_SIZE}{@render pagination()}{/if}
    {#if canJump}
      <button class="find-next" onclick={findNext} aria-label="Jump to next episode"
        ><ArrowRight size={16} strokeWidth={1.8} aria-hidden="true" />
        <span>Jump to next <span class="long">episode</span></span></button
      >
    {/if}
    {#if cards && visible.length && scrolls}
      <div class="row-arrows">
        <ScrollArrows {row} name="episodes" controls="{uid}-cards" />
      </div>
    {/if}
  </div>

  {#if visible.length && cards}
    <ol
      class="scroll-x episode-row"
      id="{uid}-cards"
      bind:this={track}
      onscroll={row.measure}
      {@attach row.observe}
    >
      {#each visible as { episode: e, index } (`${index}:${e.data}`)}
        <EpisodeCard
          episode={e}
          {index}
          next={e.data === nextEpisode?.data}
          playing={isPlaying(e.data)}
          {background}
          {downloadFrom}
          onplay={() => onplay(e, index)}
          onwatched={() => mark(e)}
        />
      {/each}
    </ol>
  {:else if visible.length}
    <ol class="episodes" start={offset + 1}>
      {#each visible as { episode: e, index } (`${index}:${e.data}`)}
        {@const p = e.progress}
        {@const playing = isPlaying(e.data)}
        {@const next = e.data === nextEpisode?.data}
        <li class={[{ watched: p?.watched, now: playing, next: next && !playing }]}>
          <button
            class="episode"
            onclick={() => onplay(e, index)}
            aria-label="Play episode {e.episode ?? index + 1}{e.name ? `: ${e.name}` : ''}"
            aria-current={playing ? "true" : undefined}
            data-next-episode={next ? "" : undefined}
          >
            <span class={["thumb", { compact: !hasArtwork }]} aria-hidden="true">
              {#if e.poster}<img
                  src={e.poster}
                  alt=""
                  loading="lazy"
                  referrerpolicy="no-referrer"
                  onerror={(event) => event.currentTarget.setAttribute("hidden", "")}
                  onload={(event) => event.currentTarget.removeAttribute("hidden")}
                />{/if}
              <span class="number">{e.episode ?? index + 1}</span>
              <span class="play-icon"
                ><Play size={22} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></span
              >
              {#if p && !p.watched && p.duration > 0}<span class="progress"
                  ><span
                    style:width={`${Math.min(100, Math.max(0, (p.position / p.duration) * 100))}%`}
                  ></span></span
                >{/if}
            </span>
            <span class="episode-text">
              <span class="episode-name">{e.name ?? `Episode ${e.episode ?? index + 1}`}</span>
              <span class="episode-meta">
                {#if playing}<span class="playing"
                    ><Volume1 size={13} strokeWidth={1.8} aria-hidden="true" /> Playing</span
                  >
                {:else if next}<span class="up-next">Up next</span>{/if}
                {#if p?.watched}<span class="watched-label"
                    ><CircleCheck size={13} strokeWidth={1.8} aria-hidden="true" /> Watched</span
                  >
                {:else if p && p.position > 30}<span
                    >{p.duration > p.position
                      ? `${formatTime(p.duration - p.position)} left`
                      : `${formatTime(p.position)} watched`}</span
                  >{/if}
                {#if e.runtime}<span
                    ><Clock3 size={13} strokeWidth={1.8} aria-hidden="true" />
                    {e.runtime} min</span
                  >{/if}
                {#if e.date}<span>{new Date(e.date).toLocaleDateString()}</span>{/if}
              </span>
              {#if e.description}<span class="episode-description">{e.description}</span>{/if}
            </span>
          </button>
          {#if downloadFrom}
            <DownloadButton
              provider={downloadFrom.provider}
              url={downloadFrom.url}
              data={e.data}
              label={e.name ?? `Episode ${e.episode ?? index + 1}`}
            />
          {/if}
          <button
            class="mark"
            onclick={() => mark(e)}
            aria-label="{p?.watched ? 'Mark unwatched' : 'Mark watched'}: {e.name ??
              `Episode ${e.episode ?? index + 1}`}"
            title={p?.watched ? "Mark unwatched" : "Mark watched"}
            aria-pressed={!!p?.watched}
          >
            {#if p?.watched}<CircleCheck
                size={19}
                strokeWidth={1.8}
                aria-hidden="true"
              />{:else}<Check size={19} strokeWidth={1.8} aria-hidden="true" />{/if}
          </button>
        </li>
      {/each}
    </ol>
  {:else}
    <div class="empty-results">
      <Search size={28} strokeWidth={1.8} aria-hidden="true" />
      <p>No episodes match “{search.trim()}”.</p>
      <button class="btn" onclick={() => (search = "")}>Clear search</button>
    </div>
  {/if}

  {#if filtered.length > PAGE_SIZE}
    <div class="list-footer">
      <span>Page {currentPage} of {pageCount}</span>
      {@render pagination(true)}
    </div>
  {/if}
</section>

{#if asking}
  <ConfirmDialog
    title="Download {askedCount}?"
    confirm="Download {askedCount}"
    danger={false}
    onconfirm={downloadAsked}
    oncancel={() => (asking = null)}
  >
    <p>
      {asking.season
        ? `Every episode of ${asking.season} that isn't downloaded or queued yet is saved on the server.`
        : "Every episode that isn't downloaded or queued yet is saved on the server."}
    </p>
  </ConfirmDialog>
{/if}

<style>
  .episode-browser {
    margin-top: 24px;
  }
  .episode-browser:focus {
    outline: none;
  }
  .episode-heading,
  .toolbar,
  .list-heading,
  .list-footer,
  .pagination {
    display: flex;
    align-items: center;
  }
  .episode-heading {
    justify-content: space-between;
    gap: 16px;
    flex-wrap: wrap;
  }
  h2.shelf-title {
    margin: 0;
  }
  .episode-heading p {
    margin: 4px 0 0;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .stop-queuing {
    margin-left: 8px;
    /* A 44px target that doesn't push the heading's line apart. */
    margin-block: -14px;
  }
  .toolbar {
    flex-wrap: wrap;
    gap: 12px;
    margin-top: 20px;
  }
  .season-picker select {
    max-width: 100%;
    min-height: 44px;
    font-weight: 600;
  }
  .episode-search {
    display: flex;
    align-items: center;
    gap: 9px;
    padding: 0 12px;
    border: 1px solid var(--line);
    background: var(--surface);
    border-radius: var(--radius-control);
    color: var(--muted);
    flex: 1;
    min-width: 190px;
    max-width: 360px;
  }
  .episode-search:focus-within {
    border-color: var(--accent);
    outline: 2px solid var(--accent);
    outline-offset: 3px;
  }
  .episode-search input {
    width: 100%;
    min-height: 44px;
    padding: 0;
    border: 0;
    background: none;
    font-size: var(--fs-body-sm);
  }
  .episode-search input:focus-visible {
    outline: none;
  }
  .episode-tools {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    justify-content: flex-end;
    gap: 8px;
    margin-left: auto;
  }
  .find-next {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    color: var(--accent);
    font-size: var(--fs-body-sm);
    min-height: 44px;
    padding: 0 4px;
    margin-left: auto;
  }
  .find-next:hover {
    text-decoration: underline;
    text-underline-offset: 4px;
  }
  .list-heading {
    flex-wrap: wrap;
    gap: 8px 16px;
    min-height: 60px;
    padding-block: 8px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  /* Over cards it is only as tall as what it holds, and often holds nothing. */
  .list-heading.cards {
    /* Its arrows' targets reach over the padding around the row. */
    position: relative;
    z-index: 1;
    min-height: 0;
    padding-block: 12px;
  }
  /* With nothing in it the line has no height, and the cards sit 10 below the heading. */
  .list-heading.bare {
    padding-block: 0;
    margin-bottom: 10px;
  }
  .row-arrows {
    display: flex;
    margin-left: auto;
  }
  .find-next + .row-arrows {
    margin-left: 0;
  }
  .list-label {
    margin-right: auto;
  }
  /* Out of the row's spacing while it says nothing, but still there to announce what a search finds. */
  .list-label:empty {
    position: absolute;
  }
  .download-all {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    min-width: 44px;
    min-height: 44px;
    padding: 0 10px;
    border-radius: var(--radius-control);
    color: var(--muted);
    font-size: var(--fs-body-sm);
  }
  .download-all:hover:not(:disabled) {
    background: var(--surface-2);
    color: var(--text);
  }
  .download-all:disabled {
    opacity: 0.4;
    cursor: default;
  }
  .pagination {
    gap: 8px;
    flex-shrink: 0;
    font-variant-numeric: tabular-nums;
  }
  .page-button {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border: 1px solid var(--line);
    border-radius: var(--radius-control);
  }
  .page-button:hover:not(:disabled) {
    color: var(--accent);
    background: var(--surface-2);
  }
  .page-button:disabled {
    opacity: 0.35;
    cursor: default;
  }
  .range-picker select {
    min-height: 44px;
    padding: 6px 38px 6px 8px;
    font-size: var(--fs-body-sm);
    font-variant-numeric: tabular-nums;
    background-color: var(--surface);
  }
  .page-total {
    font-size: var(--fs-sm);
    color: var(--muted);
  }
  .episodes {
    list-style: none;
    margin: 0;
    padding: 0;
    border-top: 1px solid var(--line);
  }
  li {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 12px;
    border-bottom: 1px solid var(--line);
    transition: background 150ms;
  }
  li:hover {
    background: var(--surface);
  }
  li.now {
    background: var(--accent-soft);
  }
  li.next {
    background: var(--surface);
  }
  .episode {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 18px;
    text-align: left;
    min-height: 52px;
    border-radius: var(--radius-sm);
    scroll-margin-block: 24px;
  }
  .thumb {
    position: relative;
    width: 148px;
    aspect-ratio: 16 / 9;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    overflow: hidden;
    border-radius: var(--radius-sm);
    background: var(--surface-2);
  }
  .thumb img {
    position: absolute;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .thumb.compact {
    width: 48px;
    aspect-ratio: 1;
    background: transparent;
  }
  .number {
    position: relative;
    font-size: var(--fs-title-lg);
    font-weight: 600;
    color: var(--muted);
    font-variant-numeric: tabular-nums;
  }
  .thumb:has(img:not([hidden])) .number {
    position: absolute;
    bottom: 6px;
    left: 7px;
    padding: 1px 6px;
    border-radius: var(--radius-xs);
    background: rgb(0 0 0 / 0.75);
    font-size: var(--fs-sm);
    color: var(--on-image);
  }
  .play-icon {
    position: absolute;
    inset: 0;
    display: grid;
    place-items: center;
    background: rgb(0 0 0 / 0.4);
    color: var(--on-image);
    opacity: 0;
    transition: opacity 150ms;
  }
  .episode:hover .play-icon,
  .episode:focus-visible .play-icon {
    opacity: 1;
  }
  .progress {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 3px;
    background: rgb(0 0 0 / 0.5);
  }
  .progress > span {
    display: block;
    height: 100%;
    background: var(--accent);
  }
  .episode-text {
    min-width: 0;
    display: flex;
    flex-direction: column;
    gap: 5px;
    padding-block: 4px;
  }
  .episode-name {
    font-size: var(--fs-body);
    font-weight: 600;
    overflow-wrap: anywhere;
  }
  .episode-meta {
    display: flex;
    align-items: center;
    flex-wrap: wrap;
    gap: 5px 14px;
    font-size: var(--fs-sm);
    color: var(--muted);
  }
  .episode-meta > span {
    display: inline-flex;
    align-items: center;
    gap: 4px;
  }
  .playing {
    color: var(--accent);
  }
  .up-next {
    color: var(--accent);
    font-weight: 600;
  }
  .next .number,
  .now .number {
    color: var(--accent);
  }
  .watched-label {
    color: var(--good);
  }
  .episode-description {
    font-size: var(--fs-body-sm);
    color: var(--muted);
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .watched .thumb {
    opacity: 0.65;
  }
  .mark {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border-radius: var(--radius-control);
    color: var(--muted);
    flex-shrink: 0;
  }
  .mark:hover {
    background: var(--surface-2);
    color: var(--text);
  }
  .mark[aria-pressed="true"] {
    color: var(--good);
  }
  .list-footer {
    justify-content: space-between;
    gap: 12px;
    margin-top: 20px;
    color: var(--muted);
    font-size: var(--fs-sm);
    font-variant-numeric: tabular-nums;
  }
  .empty-results {
    text-align: center;
    padding: 40px 16px;
    color: var(--muted);
    border-block: 1px solid var(--line);
    overflow-wrap: anywhere;
  }
  .empty-results :global(svg) {
    margin: 0 auto;
  }
  @media (max-width: 599px) {
    /* The arrows are gone here; their box would still take a gap, and the line its height. */
    .list-heading.quiet {
      padding-block: 0;
      margin-bottom: 10px;
    }
    .row-arrows {
      display: none;
    }
    .download-all span {
      display: none;
    }
    .toolbar {
      margin-top: 12px;
    }
    .toolbar {
      gap: 8px;
    }
    .season-picker,
    .episode-search {
      flex: 1 1 100%;
      min-width: 0;
    }
    .season-picker select {
      width: 100%;
      font-size: var(--fs-body-sm);
      padding-inline: 8px;
    }
    .episode-search {
      max-width: none;
    }
    .episode-search input {
      font-size: var(--fs-body-lg);
    }
    .find-next .long,
    .list-heading .page-total {
      display: none;
    }
    .list-label:not(:empty) {
      flex-basis: 100%;
    }
    .episode {
      gap: 10px;
    }
    .thumb {
      width: 96px;
    }
    .episode-description {
      display: none;
    }
    .episode-meta {
      gap: 3px 8px;
    }
    li {
      padding: 12px 8px;
      gap: 0;
    }
    .mark {
      width: 44px;
    }
    .thumb.compact {
      width: 32px;
    }
    .thumb.compact .number {
      font-size: var(--fs-title);
    }
    .list-footer {
      flex-wrap: wrap;
    }
  }
</style>
