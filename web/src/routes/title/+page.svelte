<script lang="ts">
  import { api, episodeLabel, formatTime } from "#lib/api";
  import EpisodeBrowser from "#lib/components/EpisodeBrowser.svelte";
  import HomeShelf from "#lib/components/HomeShelf.svelte";
  import LoadingSkeleton from "#lib/components/LoadingSkeleton.svelte";
  import Poster from "#lib/components/Poster.svelte";
  import SourceBadge from "#lib/components/SourceBadge.svelte";
  import TitleActions from "#lib/components/TitleActions.svelte";
  import TitleHeader from "#lib/components/TitleHeader.svelte";
  import TitleHero from "#lib/components/TitleHero.svelte";
  import { downloads } from "#lib/downloads.svelte";
  import { detailsOptions } from "#lib/home";
  import { defaultDub, nextUp } from "#lib/next-up";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import { runtimeText } from "#lib/title-rules";
  import { toasts } from "#lib/toast.svelte";
  import { type Details, type Episode } from "#lib/types";
  import { page } from "$app/state";
  import {
    ArrowLeft,
    Captions,
    ExternalLink,
    RefreshCw,
    Search,
    Star,
    User,
    Volume2,
  } from "@lucide/svelte";
  import { createQuery, useQueryClient } from "@tanstack/svelte-query";
  import { onMount, untrack } from "svelte";

  const provider = $derived(page.url.searchParams.get("provider") ?? "");
  const url = $derived(page.url.searchParams.get("url") ?? "");
  const client = useQueryClient();

  // Download buttons show each episode's state on the server as it changes. The buttons only exist when downloads are
  // turned on, so the live stream is only opened then; the tools check below says which.
  onMount(() => void downloads.refreshTools());
  const downloadsEnabled = $derived(downloads.tools?.enabled === true);
  $effect(() => (downloadsEnabled ? untrack(() => downloads.useWhileVisible()) : undefined));

  const details = createQuery(() => ({
    ...detailsOptions(provider, url),
    enabled: !!provider && !!url,
  }));
  // Progress changes while something plays; refresh the episode marks when the player moves on.
  $effect(() => {
    void player.state.data;
    void (player.state.status === "idle");
    client.invalidateQueries({ queryKey: ["details", provider, url] });
  });

  /** The audio version on screen: the one the page opened with, or the one picked since. */
  let dubChoice = $state<{ title: string; value: string } | null>(null);
  const titleKey = $derived(JSON.stringify([provider, url]));
  const dub = $derived(dubChoice?.title === titleKey ? dubChoice.value : null);

  const d = $derived(details.data);
  const canDownload = $derived(downloadsEnabled && d?.downloadable !== false);
  // Sub first, whichever the source lists first.
  const dubs = $derived(
    [...new Set((d?.episodes ?? []).map((e) => e.dub).filter((x): x is string => !!x))].sort(
      (a, b) => Number(b === "Subbed") - Number(a === "Subbed"),
    ),
  );
  const activeDub = $derived(dub && dubs.includes(dub) ? dub : defaultDub(d?.episodes ?? []));
  // A title opens in the version last watched and stays in it: marking or playing an episode must not swap the list
  // under the viewer. A cached copy can be older than what was watched since, so this waits for the visit's own answer.
  $effect(() => {
    if (dub || !d || !details.isFetchedAfterMount) return;
    const value = defaultDub(d.episodes);
    if (value) dubChoice = { title: titleKey, value };
  });
  const byDub = $derived((d?.episodes ?? []).filter((e) => !activeDub || e.dub === activeDub));
  const resumeEp = $derived(nextUp(byDub));
  const nothingToPlay = $derived(!!d && !d.movieData && !d.episodes.length && d.kind !== "torrent");
  function play(det: Details, data: string, label: string | null) {
    sources.play({
      provider: det.provider,
      url: det.url,
      data,
      title: det.name,
      label,
      details: det,
    });
  }

  /** What the Play button does and says; nothing for a title without anything to play. */
  const primary = $derived.by(() => {
    const det = d;
    if (!det) return undefined;
    if (det.movieData) {
      const data = det.movieData;
      const p = det.movieProgress;
      return {
        label:
          p && !p.watched && p.position > 30
            ? `Resume ${formatTime(p.position)}`
            : det.kind === "live"
              ? "Watch live"
              : "Play",
        start: () => play(det, data, null),
      };
    }
    if (!resumeEp) return undefined;
    const episode = resumeEp;
    const i = byDub.indexOf(episode);
    const p = episode.progress;
    const verb = p && !p.watched && p.position > 30 ? "Resume" : "Play";
    return {
      label: `${verb} ${episodeLabel({ ...episode, name: null }, i)}`,
      start: () => play(det, episode.data, episodeLabel(episode, i)),
    };
  });

  async function bookmark(list: string | null) {
    if (!d) return;
    try {
      await api.setBookmark({
        provider: d.provider,
        url: d.url,
        title: d.name,
        poster: d.poster,
        type: d.type,
        list,
      });
      client.invalidateQueries({ queryKey: ["details", provider, url] });
      // The badges on cards.
      client.invalidateQueries({ queryKey: ["bookmarks"] });
      toasts.show(list ? `Added to ${list}` : "Removed from library");
    } catch (e) {
      toasts.error(e);
    }
  }

  async function toggleWatched(e: Episode) {
    if (!d) return;
    await api.setWatched(d.provider, d.url, e.data, !e.progress?.watched).catch(toasts.error);
    client.invalidateQueries({ queryKey: ["details", provider, url] });
  }

  async function markAll(data: string[], watched: boolean) {
    if (!d) return;
    await api.setWatchedAll(d.provider, d.url, data, watched).catch(toasts.error);
    client.invalidateQueries({ queryKey: ["details", provider, url] });
  }

  /** Some providers return plots with HTML in them; show them as text with line breaks. */
  const plainText = (html: string) =>
    new DOMParser()
      .parseFromString(html.replace(/<br\s*\/?>/gi, "\n"), "text/html")
      .body.textContent?.trim() ?? "";

  /** The logo or name on the backdrop, which the header watches. */
  let brand = $state<HTMLElement>();

  let expandedPlotTitle = $state<string | null>(null);
  let plotHeight = $state<number>();
  let plotPreviewHeight = $state(0);
  const plot = $derived(d?.plot ? plainText(d.plot).replace(/\n{3,}/g, "\n\n") : "");
  const plotOverflows = $derived((plotHeight ?? 0) > plotPreviewHeight + 1);
  const plotExpanded = $derived(expandedPlotTitle === titleKey);

  const playing = (data: string) =>
    player.active &&
    player.state.provider === provider &&
    player.state.url === url &&
    player.state.data === data;
</script>

<button class="title-back" onclick={() => history.back()} aria-label="Go back">
  <ArrowLeft size={20} strokeWidth={1.8} aria-hidden="true" />
</button>

{#if details.isPending}
  <LoadingSkeleton variant="title" />
{:else if details.isError && !d}
  <div class="page failed">
    <div class="empty load-error">
      <h1>Couldn't load this title</h1>
      <p>The source didn't answer, or the page is no longer there.</p>
      <div class="empty-actions">
        <button class="btn primary" onclick={() => details.refetch()}>
          <RefreshCw size={18} strokeWidth={1.8} aria-hidden="true" /> Try again
        </button>
        <a class="btn" href="/search">
          <Search size={18} strokeWidth={1.8} aria-hidden="true" /> Search other sources
        </a>
      </div>
      <details>
        <summary>Details</summary>
        <p>{details.error?.message}</p>
        <p>{provider} · {url}</p>
        {#if /^https?:\/\//.test(url)}
          <a class="link-btn" href={url} target="_blank" rel="noreferrer">
            <ExternalLink size={16} strokeWidth={1.8} aria-hidden="true" /> Open original page
          </a>
        {/if}
      </details>
    </div>
  </div>
{:else if d}
  {#key titleKey}
    <TitleHero details={d} bind:brand />
    <TitleHeader name={d.name} logo={d.logo} watch={brand} />
  {/key}
  <div class="page below">
    {#key titleKey}
      <TitleActions
        details={d}
        {nothingToPlay}
        play={primary}
        download={d.kind !== "live" && canDownload ? (d.movieData ?? undefined) : undefined}
        onbookmark={bookmark}
      />
    {/key}

    <div class="facts">
      {#if d.year}<span class="main">{d.year}</span>{/if}
      {#if d.duration}<span class="main">{runtimeText(d.duration)}</span>{/if}
      {#if d.contentRating}<span class="rating">{d.contentRating}</span>{/if}
      {#if d.score}<span class="score">
          <Star size={14} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
          {d.score.toFixed(1)}
        </span>{/if}
      {#if d.showStatus}<span class="muted">{d.showStatus}</span>{/if}
      <SourceBadge provider={d.provider} />
    </div>

    {#if plot}
      <div class="plot">
        <div class="plot-measure" bind:clientHeight={plotPreviewHeight} aria-hidden="true"></div>
        <button
          class={["plot-hitbox", { expanded: plotOverflows && plotExpanded }]}
          type="button"
          disabled={!plotOverflows}
          aria-expanded={plotOverflows ? plotExpanded : undefined}
          aria-controls="title-plot"
          aria-label={plotOverflows
            ? plotExpanded
              ? "Collapse description"
              : "Expand description"
            : undefined}
          onclick={() => (expandedPlotTitle = plotExpanded ? null : titleKey)}
        >
          <span
            class={["plot-content", { revealed: plotExpanded || !plotOverflows }]}
            style:height={plotHeight == null || !plotPreviewHeight
              ? "auto"
              : `${plotExpanded ? plotHeight : Math.min(plotHeight, plotPreviewHeight)}px`}
          >
            <span id="title-plot" bind:clientHeight={plotHeight}>{plot}</span>
          </span>
          {#if plotOverflows}
            <svg class="plot-chevron" viewBox="0 0 24 24" aria-hidden="true">
              <path d="m6 9 6 6 6-6" />
            </svg>
          {/if}
        </button>
      </div>
    {/if}

    {#if d.episodes.length}
      {#key titleKey}
        <EpisodeBrowser
          episodes={byDub}
          seasons={d.seasons}
          nextEpisode={resumeEp}
          onplay={(episode, index) => play(d, episode.data, episodeLabel(episode, index))}
          onwatched={toggleWatched}
          onmark={markAll}
          isPlaying={playing}
          downloadFrom={canDownload
            ? { provider: d.provider, url: d.url, title: d.name }
            : undefined}
          background={d.background}
          version={activeDub}
          fresh={details.isFetchedAfterMount}
        >
          {#snippet audio(resetFilters: () => void)}
            {#if dubs.length > 1}
              <div class="seg lit-edge" role="group" aria-label="Audio version">
                {#each dubs as x (x)}
                  <button
                    aria-pressed={x === activeDub}
                    class:on={x === activeDub}
                    onclick={() => {
                      resetFilters();
                      dubChoice = { title: titleKey, value: x };
                    }}
                  >
                    {#if x === "Dubbed"}
                      <Volume2 size={15} strokeWidth={1.8} aria-hidden="true" />{:else}
                      <Captions size={15} strokeWidth={1.8} aria-hidden="true" />{/if}
                    {x === "Dubbed" ? "Dub" : x === "Subbed" ? "Sub" : x}
                  </button>
                {/each}
              </div>
            {/if}
          {/snippet}
        </EpisodeBrowser>
      {/key}
    {/if}

    {#key titleKey}
      {#if d.actors.length}
        <div class="cast">
          <HomeShelf title="Cast">
            {#each d.actors.slice(0, 20) as a, i (`${i}:${a.name}${a.role ?? ""}`)}
              <div class="actor">
                <div class="face">
                  <User size={32} strokeWidth={1.8} aria-hidden="true" />
                  {#if a.image}<img
                      src={a.image}
                      alt=""
                      loading="lazy"
                      referrerpolicy="no-referrer"
                      onerror={(event) => event.currentTarget.setAttribute("hidden", "")}
                    />{/if}
                </div>
                <div class="a-name">{a.name}</div>
                {#if a.role}<div class="a-role">{a.role}</div>{/if}
              </div>
            {/each}
          </HomeShelf>
        </div>
      {/if}

      {#if d.recommendations.length}
        <HomeShelf title="More like this">
          {#each d.recommendations as r, i (`${i}:${r.url}`)}
            <Poster
              provider={r.provider}
              url={r.url}
              name={r.name}
              poster={r.poster}
              meta={r.year ? String(r.year) : ""}
              quality={r.quality}
            />
          {/each}
        </HomeShelf>
      {/if}
    {/key}
  </div>
{/if}

<style>
  /* Stays in its corner as the page scrolls, level with the cast button in the other one. */
  .title-back {
    position: fixed;
    top: calc(8px + env(safe-area-inset-top, 0px));
    left: calc(12px + env(safe-area-inset-left, 0px));
    z-index: 30;
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border: 1px solid var(--line);
    border-radius: 50%;
    background: color-mix(in srgb, var(--bg) 70%, transparent);
    backdrop-filter: blur(10px);
  }
  /* A notice about a browser check stands at the top of the page, beside the button. */
  @media (max-width: 899px) {
    :global(main:has(.title-back) .checks) {
      padding-left: 64px;
    }
  }
  /* The backdrop above has already cleared the navigation. */
  .below {
    padding-top: 0;
  }
  .facts {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px;
    margin-top: 20px;
    font-size: var(--fs-body);
    line-height: 24px;
  }
  .main {
    font-size: var(--fs-body-lg);
    font-weight: 700;
  }
  .rating {
    border: 1px solid rgb(255 255 255 / 0.4);
    border-radius: var(--radius-xs);
    padding: 0 6px;
    font-size: var(--fs-body-sm);
    line-height: 20px;
  }
  .score {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    color: var(--warning);
  }
  .plot {
    position: relative;
    margin: 12px 0 0;
    color: var(--muted);
    max-width: 640px;
    font-size: var(--fs-body);
    line-height: 22px;
  }
  .plot-measure {
    position: absolute;
    height: 3lh;
    visibility: hidden;
    pointer-events: none;
  }
  .plot-hitbox {
    position: relative;
    display: block;
    width: 100%;
    text-align: start;
    border-radius: var(--radius-sm);
    transition: padding-bottom 360ms cubic-bezier(0.22, 1, 0.36, 1);
  }
  /* Room for the chevron below the last line, which it would otherwise cover. */
  .plot-hitbox.expanded {
    padding-bottom: 28px;
  }
  .plot-hitbox:disabled {
    cursor: default;
    opacity: 1;
  }
  .plot-content {
    display: block;
    overflow: hidden;
    mask-image: linear-gradient(to bottom, #000 calc(100% - 1.5lh), transparent);
    mask-size: 100% 100%;
    mask-repeat: no-repeat;
    transition:
      height 360ms cubic-bezier(0.22, 1, 0.36, 1),
      mask-size 360ms cubic-bezier(0.22, 1, 0.36, 1);
  }
  .plot-content.revealed {
    mask-size: 100% calc(100% + 1.5lh);
  }
  #title-plot {
    display: block;
    white-space: pre-line;
    overflow-wrap: anywhere;
  }
  /* Over the fade while collapsed; the bottom edge carries it down as the text opens. */
  .plot-chevron {
    position: absolute;
    bottom: 0;
    left: 50%;
    width: 24px;
    height: 24px;
    margin-left: -12px;
    fill: none;
    stroke: currentColor;
    stroke-width: 2px;
    stroke-linecap: round;
    stroke-linejoin: round;
    pointer-events: none;
  }
  /* Flipping the path flattens the chevron into a line and bends it the other way, at an even stroke. */
  .plot-chevron path {
    vector-effect: non-scaling-stroke;
    transform-origin: 12px 12px;
    transition: transform 360ms cubic-bezier(0.22, 1, 0.36, 1);
  }
  .expanded .plot-chevron path {
    transform: scaleY(-1);
  }
  @media (prefers-reduced-motion: reduce) {
    .plot-hitbox,
    .plot-content,
    .plot-chevron path {
      transition: none;
    }
  }
  .seg {
    display: inline-flex;
    align-self: flex-start;
    position: relative;
    background: rgb(255 255 255 / 0.08);
    border-radius: var(--radius-full);
    padding: 3px;
    flex-wrap: wrap;
    max-width: 100%;
  }
  .seg button {
    position: relative;
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 34px;
    padding: 4px 14px;
    border-radius: var(--radius-full);
    font-weight: 600;
    font-size: var(--fs-body);
    color: var(--muted);
  }
  /* Slimmer than a finger, whose target reaches past it. */
  .seg button::after {
    content: "";
    position: absolute;
    inset: -5px 0;
  }
  .seg button.on {
    background: rgb(255 255 255 / 0.14);
    color: var(--text);
  }
  /* The row starts 8 early, so that the first circle, centred in its 96, stands at the gutter. */
  .cast :global(.scroll-x) {
    gap: 0;
    margin-inline: calc(-1 * var(--gutter));
    padding-inline: calc(var(--gutter) - 8px);
    scroll-padding-inline: calc(var(--gutter) - 8px);
  }
  .actor {
    width: 96px;
    flex-shrink: 0;
    text-align: center;
    scroll-snap-align: start;
  }
  .face {
    position: relative;
    display: grid;
    place-items: center;
    width: 80px;
    height: 80px;
    margin: 0 auto 8px;
    border-radius: 50%;
    overflow: hidden;
    background: var(--surface-2);
    color: var(--muted);
  }
  .face img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    background: var(--surface-2);
  }
  .a-name {
    display: -webkit-box;
    overflow: hidden;
    font-size: var(--fs-body);
    font-weight: 600;
    line-height: 18px;
    overflow-wrap: anywhere;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }
  .a-role {
    overflow: hidden;
    color: var(--muted);
    font-size: var(--fs-sm);
    line-height: 16px;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  @media (max-width: 599px) {
    .seg button {
      padding-inline: 10px;
      gap: 5px;
      font-size: var(--fs-body-sm);
    }
  }
  /* Below the Back button. */
  @media (max-width: 899px) {
    .failed {
      padding-top: calc(60px + env(safe-area-inset-top, 0px));
    }
  }
  .load-error {
    max-width: 520px;
    margin: 0 auto;
    padding-top: 8px;
  }
  .load-error h1 {
    color: var(--text);
    font-size: var(--fs-title-lg);
  }
  .load-error > p {
    margin: 10px 0 20px;
  }
  .load-error details {
    margin-top: 16px;
    overflow-wrap: anywhere;
    font-size: var(--fs-body-sm);
  }
  .load-error summary {
    min-height: 44px;
    align-content: center;
    cursor: pointer;
  }
  .empty-actions {
    display: flex;
    flex-wrap: wrap;
    gap: 8px;
    justify-content: center;
  }
</style>
