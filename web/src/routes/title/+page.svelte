<script lang="ts">
  import { api, episodeLabel, formatTime } from "#lib/api";
  import DownloadButton from "#lib/components/DownloadButton.svelte";
  import EpisodeBrowser from "#lib/components/EpisodeBrowser.svelte";
  import { downloads } from "#lib/downloads.svelte";
  import LoadingSkeleton from "#lib/components/LoadingSkeleton.svelte";
  import Poster from "#lib/components/Poster.svelte";
  import { defaultDub, nextUp } from "#lib/next-up";
  import { player } from "#lib/player.svelte";
  import { sources } from "#lib/sources.svelte";
  import { toasts } from "#lib/toast.svelte";
  import { typeLabel } from "#lib/type-label";
  import { BOOKMARK_LISTS, type Details, type Episode } from "#lib/types";
  import { page } from "$app/state";
  import {
    ArrowLeft,
    Bookmark,
    Captions,
    ChevronDown,
    ExternalLink,
    Film,
    Play,
    RefreshCw,
    Search,
    Star,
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
    queryKey: ["details", provider, url],
    queryFn: () => api.details(provider, url),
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
  const dubs = $derived([
    ...new Set((d?.episodes ?? []).map((e) => e.dub).filter((x): x is string => !!x)),
  ]);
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

  /** Some providers return plots with HTML in them; show them as text with line breaks. */
  const plainText = (html: string) =>
    new DOMParser()
      .parseFromString(html.replace(/<br\s*\/?>/gi, "\n"), "text/html")
      .body.textContent?.trim() ?? "";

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

{#if details.isPending}
  <LoadingSkeleton variant="title" />
{:else if details.isError && !d}
  <div class="page detail">
    <button class="back" onclick={() => history.back()} aria-label="Go back"
      ><ArrowLeft size={18} strokeWidth={1.8} aria-hidden="true" /></button
    >
    <div class="empty load-error">
      <h1>Couldn't load this title</h1>
      <p>The source didn't answer, or the page is no longer there.</p>
      <div class="empty-actions">
        <button class="btn primary" onclick={() => details.refetch()}
          ><RefreshCw size={18} strokeWidth={1.8} aria-hidden="true" /> Try again</button
        >
        <a class="btn" href="/search"
          ><Search size={18} strokeWidth={1.8} aria-hidden="true" /> Search other sources</a
        >
      </div>
      <details>
        <summary>Details</summary>
        <p>{details.error?.message}</p>
        <p>{provider} · {url}</p>
        {#if /^https?:\/\//.test(url)}
          <a class="link-btn" href={url} target="_blank" rel="noreferrer"
            ><ExternalLink size={16} strokeWidth={1.8} aria-hidden="true" /> Open original page</a
          >
        {/if}
      </details>
    </div>
  </div>
{:else if d}
  <div
    class="hero"
    style:--hero={d.background || d.poster ? `url("${d.background || d.poster}")` : "none"}
  ></div>
  <div class="page detail">
    <button class="back" onclick={() => history.back()} aria-label="Go back"
      ><ArrowLeft size={18} strokeWidth={1.8} aria-hidden="true" /></button
    >
    <div class="head">
      <div class="poster">
        {#if d.poster}<img src={d.poster} alt="" referrerpolicy="no-referrer" />{:else}<Film
            size={36}
            strokeWidth={1.8}
            aria-hidden="true"
          />{/if}
      </div>
      <div class="info">
        <h1 class:sr-only={!!d.logo}>{d.name}</h1>
        {#if d.logo}
          <img class="logo" src={d.logo} alt="" referrerpolicy="no-referrer" />
        {/if}
        <div class="facts">
          {#if d.year}<span>{d.year}</span>{/if}
          {#if d.score}<span class="score"
              ><Star size={14} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
              {d.score.toFixed(1)}</span
            >{/if}
          {#if d.contentRating}<span class="badge">{d.contentRating}</span>{/if}
          {#if d.duration}<span>{d.duration} min</span>{/if}
          {#if d.showStatus}<span>{d.showStatus}</span>{/if}
          {#if /^https?:\/\//.test(d.url)}
            <a class="muted source-link" href={d.url} target="_blank" rel="noreferrer" title={d.url}
              ><ExternalLink size={13} strokeWidth={1.8} aria-hidden="true" /> {d.provider}</a
            >
          {:else}
            <span class="muted">{d.provider}</span>
          {/if}
        </div>
        {#if d.tags.length}<div class="tags">
            {d.tags.slice(0, 6).map(typeLabel).join(" · ")}
          </div>{/if}

        <div class="actions">
          {#if nothingToPlay}
            <p class="nothing">
              <strong>Nothing to play here yet</strong>
              <span
                >{d.kind === "movie" || d.kind === "live"
                  ? "This source has no video for it."
                  : "This source lists no episodes for it."}</span
              >
            </p>
            <a class="btn primary" href="/search?q={encodeURIComponent(d.name)}"
              ><Search size={18} strokeWidth={1.8} aria-hidden="true" /> Search other sources</a
            >
          {:else}
            <div class="play-row">
              {#if d.movieData}
                {@const p = d.movieProgress}
                <button class="btn primary" onclick={() => play(d, d.movieData!, null)}>
                  <Play size={18} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
                  {p && !p.watched && p.position > 30
                    ? `Resume ${formatTime(p.position)}`
                    : d.kind === "live"
                      ? "Watch live"
                      : "Play"}
                </button>
                {#if d.kind !== "live" && downloads.tools?.enabled}
                  <DownloadButton
                    provider={d.provider}
                    url={d.url}
                    data={d.movieData}
                    label={d.name}
                  />
                {/if}
              {:else if resumeEp}
                {@const i = byDub.indexOf(resumeEp)}
                <button
                  class="btn primary"
                  onclick={() => play(d, resumeEp.data, episodeLabel(resumeEp, i))}
                >
                  <Play size={18} fill="currentColor" strokeWidth={1.8} aria-hidden="true" />
                  {resumeEp.progress &&
                  !resumeEp.progress.watched &&
                  resumeEp.progress.position > 30
                    ? "Resume"
                    : "Play"}
                  {episodeLabel({ ...resumeEp, name: null }, i)}
                </button>
              {:else if d.kind === "torrent"}
                <span class="muted">Torrents aren't supported.</span>
              {/if}
            </div>
          {/if}
          <label class={["bm", { saved: !!d.bookmarked }]}>
            <span class="bm-icon"
              ><Bookmark
                size={18}
                fill={d.bookmarked ? "currentColor" : "none"}
                strokeWidth={1.8}
                aria-hidden="true"
              /></span
            >
            <select
              value={d.bookmarked ?? ""}
              onchange={(e) => bookmark(e.currentTarget.value || null)}
              aria-label="Library list"
            >
              <option value="">{d.bookmarked ? "Remove from library" : "Add to library"}</option>
              {#each BOOKMARK_LISTS as l (l)}<option value={l}
                  >{l[0].toUpperCase() + l.slice(1)}</option
                >{/each}
            </select>
            <span class="bm-chevron"
              ><ChevronDown size={16} strokeWidth={1.8} aria-hidden="true" /></span
            >
          </label>
        </div>
      </div>
    </div>

    {#if plot}
      <div class="plot">
        <div class="plot-measure" bind:clientHeight={plotPreviewHeight} aria-hidden="true"></div>
        <button
          class="plot-hitbox"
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
        </button>
        {#if plotOverflows}
          <button
            class="plot-toggle"
            type="button"
            aria-expanded={plotExpanded}
            aria-controls="title-plot"
            onclick={() => (expandedPlotTitle = plotExpanded ? null : titleKey)}
          >
            {plotExpanded ? "Show less" : "Show more"}
            <span class={["plot-chevron", { expanded: plotExpanded }]}>
              <ChevronDown size={16} strokeWidth={1.8} aria-hidden="true" />
            </span>
          </button>
        {/if}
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
          isPlaying={playing}
          downloadFrom={downloads.tools?.enabled ? { provider: d.provider, url: d.url } : undefined}
        >
          {#snippet audio(resetFilters: () => void)}
            {#if dubs.length > 1}
              <div class="seg" role="group" aria-label="Audio version">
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

    {#if d.actors.length}
      <h2 class="section-title">Cast</h2>
      <div class="scroll-x cast">
        {#each d.actors.slice(0, 20) as a, i (`${i}:${a.name}${a.role ?? ""}`)}
          <div class="actor">
            <div class="face">
              {#if a.image}<img
                  src={a.image}
                  alt=""
                  loading="lazy"
                  referrerpolicy="no-referrer"
                />{/if}
            </div>
            <div class="a-name">{a.name}</div>
            {#if a.role}<div class="a-role">{a.role}</div>{/if}
          </div>
        {/each}
      </div>
    {/if}

    {#if d.recommendations.length}
      <h2 class="section-title">More like this</h2>
      <div class="scroll-x">
        {#each d.recommendations as r, i (`${i}:${r.url}`)}
          <Poster
            provider={r.provider}
            url={r.url}
            name={r.name}
            poster={r.poster}
            meta={r.year ? String(r.year) : ""}
          />
        {/each}
      </div>
    {/if}
  </div>
{/if}

<style>
  .hero {
    position: absolute;
    inset: 0 0 auto 0;
    height: 480px;
    background-image:
      linear-gradient(180deg, color-mix(in srgb, var(--bg) 20%, transparent), var(--bg)),
      var(--hero);
    background-size: cover;
    background-position: center 20%;
    z-index: 0;
    pointer-events: none;
    opacity: 0.4;
    mask-image: linear-gradient(180deg, #000 40%, transparent);
  }
  .detail {
    position: relative;
  }
  .back {
    width: 44px;
    height: 44px;
    display: grid;
    place-items: center;
    border-radius: 50%;
    background: rgb(0 0 0 / 0.35);
    margin-bottom: 24px;
  }
  .head {
    display: flex;
    gap: 28px;
    align-items: center;
  }
  .poster {
    display: grid;
    place-items: center;
    color: var(--muted);
    width: 112px;
    aspect-ratio: 2 / 3;
    flex-shrink: 0;
    border-radius: var(--radius);
    overflow: hidden;
    background: var(--surface);
    box-shadow: 0 12px 40px rgb(0 0 0 / 0.5);
  }
  .poster img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .info {
    min-width: 0;
    flex: 1;
  }
  h1 {
    font-size: clamp(24px, 3.5vw, 42px);
    text-wrap: balance;
    font-weight: 700;
  }
  .logo {
    max-width: 100%;
    max-height: 72px;
    object-fit: contain;
    object-position: left;
  }
  .facts {
    display: flex;
    flex-wrap: wrap;
    gap: 4px 12px;
    margin-top: 8px;
    font-size: var(--fs-body);
  }
  .score {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    color: var(--warning);
  }
  .badge {
    border: 1px solid var(--line);
    border-radius: var(--radius-xs);
    padding: 0 5px;
    font-size: var(--fs-sm);
  }
  .tags {
    margin-top: 4px;
    font-size: var(--fs-body-sm);
    color: var(--muted);
  }
  .actions {
    display: flex;
    flex-wrap: wrap;
    align-items: center;
    gap: 12px;
    margin-top: 18px;
  }
  .actions .btn {
    min-height: 48px;
    padding-inline: 20px;
    line-height: 1.3;
  }
  .play-row {
    display: flex;
    align-items: center;
    gap: 10px;
    min-width: 0;
  }
  /* Beside Play, the download control is a button of its own rather than a loose icon. */
  .play-row :global(.download) {
    width: 48px;
    height: 48px;
    border: 1px solid var(--line);
    background: var(--surface-2);
  }
  .nothing {
    display: grid;
    flex-basis: 100%;
    gap: 2px;
    margin: 0;
  }
  .nothing span {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  .bm {
    position: relative;
    display: inline-flex;
    min-width: 0;
    max-width: 100%;
    color: var(--muted);
  }
  .bm-icon,
  .bm-chevron {
    position: absolute;
    top: 50%;
    display: flex;
    transform: translateY(-50%);
    pointer-events: none;
  }
  .bm-icon {
    left: 14px;
  }
  .bm-chevron {
    right: 14px;
  }
  .bm select {
    appearance: none;
    display: inline-flex;
    align-items: center;
    width: 100%;
    max-width: 100%;
    min-height: 48px;
    padding: 12px 42px;
    border-radius: var(--radius-control);
    font-weight: 600;
    line-height: 1.3;
    cursor: pointer;
    transition:
      background-color 150ms,
      border-color 150ms;
  }
  .bm select:hover {
    background: var(--surface-3);
  }
  .bm.saved {
    color: var(--accent);
  }
  .bm.saved select {
    background-color: var(--accent-soft);
    border-color: color-mix(in srgb, var(--accent) 35%, transparent);
  }
  .bm.saved select:hover {
    background-color: color-mix(in srgb, var(--accent) 20%, var(--surface-2));
  }
  .plot {
    position: relative;
    margin: 28px 0 0;
    color: var(--muted);
    max-width: 75ch;
    line-height: 1.75;
  }
  .plot-measure {
    position: absolute;
    height: 3lh;
    visibility: hidden;
    pointer-events: none;
  }
  .plot-hitbox {
    display: block;
    width: 100%;
    text-align: start;
    border-radius: var(--radius-sm);
  }
  .plot-hitbox:disabled {
    cursor: default;
    opacity: 1;
  }
  .plot-content {
    display: block;
    overflow: hidden;
    mask-image: linear-gradient(to bottom, #000 calc(100% - 1lh), transparent);
    mask-size: 100% 100%;
    mask-repeat: no-repeat;
    transition:
      height 360ms cubic-bezier(0.22, 1, 0.36, 1),
      mask-size 360ms cubic-bezier(0.22, 1, 0.36, 1);
  }
  .plot-content.revealed {
    mask-size: 100% calc(100% + 1lh);
  }
  #title-plot {
    display: block;
    white-space: pre-line;
    overflow-wrap: anywhere;
  }
  .plot-toggle {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    border-radius: var(--radius-control);
    color: var(--text);
    font-size: var(--fs-body);
    font-weight: 600;
    margin-top: 2px;
    min-height: 44px;
  }
  .plot-toggle:hover {
    color: var(--accent);
    text-decoration: underline;
    text-underline-offset: 3px;
  }
  .plot-chevron {
    display: flex;
    transition: transform 220ms cubic-bezier(0.16, 1, 0.3, 1);
  }
  .plot-chevron.expanded {
    transform: rotate(180deg);
  }
  @media (prefers-reduced-motion: reduce) {
    .plot-content,
    .plot-chevron {
      transition: none;
    }
  }
  .seg {
    display: inline-flex;
    align-self: flex-start;
    background: var(--surface-2);
    border-radius: var(--radius-full);
    padding: 3px;
    flex-wrap: wrap;
    max-width: 100%;
  }
  .seg button {
    display: inline-flex;
    align-items: center;
    gap: 6px;
    min-height: 44px;
    padding: 6px 14px;
    border-radius: var(--radius-full);
    font-weight: 600;
    font-size: var(--fs-body);
    color: var(--muted);
  }
  .seg button.on {
    background: var(--surface-3);
    color: var(--text);
  }
  .cast {
    gap: 14px;
  }
  .actor {
    width: 84px;
    flex-shrink: 0;
    text-align: center;
  }
  .face {
    width: 72px;
    height: 72px;
    margin: 0 auto 6px;
    border-radius: 50%;
    overflow: hidden;
    background: var(--surface-2);
  }
  .face img {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .a-name {
    font-size: var(--fs-body-sm);
    font-weight: 600;
  }
  .a-role {
    font-size: var(--fs-sm);
    color: var(--muted);
  }
  @media (max-width: 599px) {
    .hero {
      height: 360px;
      background-position: center top;
    }
    .detail {
      padding-top: 12px;
    }
    .back {
      width: 44px;
      height: 44px;
      margin-bottom: 8px;
    }
    .head {
      display: grid;
      grid-template-columns: 96px minmax(0, 1fr);
      grid-template-rows: auto auto 1fr auto;
      align-items: start;
      gap: 0 16px;
    }
    .poster {
      width: 100%;
      grid-row: 1 / 4;
    }
    .info {
      display: contents;
    }
    h1,
    .logo {
      grid-column: 2;
      grid-row: 1;
    }
    h1 {
      font-size: clamp(25px, 7vw, 32px);
      overflow-wrap: anywhere;
    }
    .facts {
      grid-column: 2;
      grid-row: 2;
      gap: 5px 10px;
      font-size: var(--fs-sm);
    }
    .tags {
      grid-column: 2;
      grid-row: 3;
    }
    .actions {
      grid-column: 1 / -1;
      grid-row: 4;
      display: grid;
      grid-template-columns: 1fr;
      gap: 10px;
      margin-top: 20px;
    }
    .actions .btn {
      min-width: 0;
      min-height: 48px;
      white-space: normal;
      text-align: center;
      padding: 10px;
    }
    .play-row .btn {
      flex: 1;
    }
    .bm {
      display: flex;
      min-width: 0;
    }
    .bm select {
      width: 100%;
      min-height: 48px;
      border-radius: var(--radius-control);
      padding-inline: 38px 30px;
      text-overflow: ellipsis;
    }
    .bm-icon {
      left: 12px;
    }
    .bm-chevron {
      right: 10px;
    }
    .plot {
      margin-top: 20px;
      font-size: var(--fs-body-app);
      line-height: 1.65;
    }
    .plot-measure {
      height: 2lh;
    }
    .detail .section-title {
      margin-top: 30px;
      margin-bottom: 14px;
    }
    .detail .scroll-x {
      margin-right: calc(-1 * var(--gutter));
      padding-right: var(--gutter);
      overscroll-behavior-inline: contain;
    }
    .actor {
      width: 90px;
    }
    .face {
      width: 76px;
      height: 76px;
      margin-bottom: 8px;
    }
    .a-name {
      font-size: var(--fs-body-sm);
      line-height: 1.35;
    }
    .a-role {
      margin-top: 3px;
      font-size: var(--fs-sm);
      line-height: 1.35;
    }
    .seg button {
      padding-inline: 10px;
      gap: 5px;
      font-size: var(--fs-body-sm);
    }
  }
  @media (max-width: 359px) {
    .head {
      grid-template-columns: 82px minmax(0, 1fr);
      gap: 0 14px;
    }
  }
  @media (min-width: 900px) {
    .poster {
      width: 208px;
    }
    h1 {
      font-size: clamp(32px, 3.5vw, 46px);
    }
    .hero {
      height: 520px;
    }
  }
  .source-link {
    display: inline-flex;
    align-items: center;
    gap: 4px;
    text-decoration: none;
  }
  .source-link:hover {
    text-decoration: underline;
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
