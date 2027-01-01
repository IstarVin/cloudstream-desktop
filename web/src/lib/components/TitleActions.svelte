<script lang="ts">
  import {
    Bookmark,
    Check,
    Ellipsis,
    ExternalLink,
    Play,
    Search,
    TextSearch,
  } from "@lucide/svelte";
  import { LOCAL_SOURCE } from "../local";
  import { BOOKMARK_LISTS, type Details } from "../types";
  import DownloadButton from "./DownloadButton.svelte";

  /** Play, and beside it the circles for the library, a movie's download, a file's match and the source's own page. */
  let {
    details: d,
    nothingToPlay,
    play,
    download,
    onbookmark,
  }: {
    details: Details;
    nothingToPlay: boolean;
    play?: { label: string; start: () => void };
    /** The movie's data, when the server can download it. */
    download?: string;
    onbookmark: (list: string | null) => void;
  } = $props();

  const uid = $props.id();
  let open = $state(false);
  let root: HTMLElement;
  let more = $state<HTMLButtonElement>();

  const web = $derived(/^https?:\/\//.test(d.url));
  /** A title made of files can have been taken for another one. */
  const match = $derived(
    d.provider === LOCAL_SOURCE && d.type !== "Others"
      ? `/settings/local?${new URLSearchParams({ titles: "all", find: d.name })}`
      : null,
  );
  const count = $derived(1 + (download ? 1 : 0) + (web ? 1 : 0) + (match ? 1 : 0));
  const badge = $derived(
    !d.bookmarked ? "" : d.bookmarked === "completed" ? "completed" : "in your library",
  );

  /** Where the page draws the list itself, the arrow keys open it, so that a change is always a choice. */
  const opensList = typeof CSS !== "undefined" && CSS.supports("appearance", "base-select");
  /** The library list was last used with a pointer rather than the keyboard. */
  let byPointer = false;

  function pick(list: string | null) {
    onbookmark(list);
    // Elsewhere a closed list changes with each arrow key, and that must leave the circles and the focus be.
    if (!open || !(byPointer || opensList)) return;
    open = false;
    more?.focus();
  }

  function keydown(e: KeyboardEvent) {
    // Escape in the list of libraries only closes that list.
    if (!open || e.key !== "Escape" || (e.target as Element).closest?.("option")) return;
    open = false;
    // Only for what was here, or had nothing: a field elsewhere on the page keeps the focus.
    if (document.activeElement === document.body || root.contains(document.activeElement))
      more?.focus();
  }

  function focusLeft(e: FocusEvent) {
    if (e.relatedTarget && !root.contains(e.relatedTarget as Node)) open = false;
  }

  // On release rather than press, which also starts a scroll; and not `click`, which iOS doesn't send for bare page.
  function pressed(e: PointerEvent) {
    if (open && !root.contains(e.target as Node)) open = false;
  }
</script>

<svelte:window onkeydown={keydown} onpointerup={pressed} />

{#snippet library()}
  <label class="circle bm" title="Library">
    <Bookmark
      size={22}
      fill={d.bookmarked ? "currentColor" : "none"}
      strokeWidth={1.8}
      aria-hidden="true"
    />
    <select
      value={d.bookmarked ?? ""}
      onpointerdown={() => (byPointer = true)}
      onkeydown={() => (byPointer = false)}
      onchange={(e) => pick(e.currentTarget.value || null)}
      aria-label="Library list"
    >
      <option value="">{d.bookmarked ? "Remove from library" : "Add to library"}</option>
      {#each BOOKMARK_LISTS as l (l)}<option value={l}>{l[0].toUpperCase() + l.slice(1)}</option
        >{/each}
    </select>
  </label>
{/snippet}

{#if nothingToPlay}
  <p class="nothing">
    <strong>Nothing to play here yet</strong>
    <span
      >{d.kind === "movie" || d.kind === "live"
        ? "This source has no video for it."
        : "This source lists no episodes for it."}</span
    >
  </p>
{/if}

<div class="title-actions" bind:this={root} onfocusout={focusLeft}>
  <!-- A label that no longer fits wraps out of sight and leaves the icon; it is still the button's name. -->
  {#if nothingToPlay}
    <a class="play" href="/search?q={encodeURIComponent(d.name)}">
      <span class="fit"
        ><span class="icon"><Search size={18} strokeWidth={1.8} aria-hidden="true" /></span>
        <span>Search other sources</span></span
      >
    </a>
  {:else if play}
    <button class="play" onclick={play.start}>
      <span class="fit"
        ><span class="icon"
          ><Play size={18} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></span
        >
        <span>{play.label}</span></span
      >
    </button>
  {:else if d.kind === "torrent"}
    <span class="torrents">Torrents aren't supported.</span>
  {/if}

  {#if count > 1}
    <div class="more-group">
      <button
        bind:this={more}
        class="circle more"
        aria-expanded={open}
        aria-controls="{uid}-more"
        aria-label={badge ? `More actions, ${badge}` : "More actions"}
        title="More actions"
        onclick={() => (open = !open)}
      >
        <Ellipsis size={22} strokeWidth={1.8} aria-hidden="true" />
        {#if badge && !open}
          <span class="badge" aria-hidden="true">
            {#if badge === "completed"}
              <Check size={12} strokeWidth={3} />
            {:else}
              <Bookmark size={12} fill="currentColor" />
            {/if}
          </span>
        {/if}
      </button>
      <div id="{uid}-more" class={["tray", { open }]} style:--count={count} inert={!open}>
        <div class="circles">
          {@render library()}
          {#if download}
            <div class="circle download-circle">
              <DownloadButton
                provider={d.provider}
                url={d.url}
                data={download}
                label={d.name}
                size={22}
                menu
              />
            </div>
          {/if}
          {#if match}
            <a class="circle" href={match} aria-label="Change match" title="Change match">
              <TextSearch size={22} strokeWidth={1.8} aria-hidden="true" />
            </a>
          {/if}
          {#if web}
            <a
              class="circle"
              href={d.url}
              target="_blank"
              rel="noreferrer"
              aria-label="Open source page"
              title={d.url}
            >
              <ExternalLink size={22} strokeWidth={1.8} aria-hidden="true" />
            </a>
          {/if}
        </div>
      </div>
    </div>
  {:else}
    {@render library()}
  {/if}
</div>

<style>
  .nothing {
    display: grid;
    gap: 2px;
    margin: 0 0 12px;
    text-align: center;
  }
  .nothing span {
    color: var(--muted);
    font-size: var(--fs-body);
  }
  .title-actions {
    display: flex;
    align-items: center;
    gap: 12px;
  }
  .play {
    flex: 1 1 0;
    min-width: 52px;
    height: 52px;
    padding: 0 14px;
    border-radius: var(--radius-full);
    background: var(--accent);
    color: var(--accent-ink);
    font-size: var(--fs-body-lg);
    font-weight: 600;
  }
  .play:hover {
    background: var(--accent-strong);
  }
  .fit {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    align-content: flex-start;
    column-gap: 8px;
    height: 52px;
    overflow: hidden;
    line-height: 52px;
    white-space: nowrap;
  }
  .icon {
    display: grid;
    place-items: center;
    height: 52px;
  }
  .torrents {
    flex: 1;
    min-width: 0;
    color: var(--muted);
  }
  .circle {
    position: relative;
    display: grid;
    place-items: center;
    width: 52px;
    height: 52px;
    flex-shrink: 0;
    border-radius: 50%;
    background: var(--surface-2);
    cursor: pointer;
  }
  .circle:hover {
    background: var(--surface-3);
  }
  /* Inside the circle, where the tray doesn't cut it off. */
  .circle:focus-visible,
  .circle:has(select:focus-visible) {
    outline: 2px solid var(--accent);
    outline-offset: -2px;
  }
  /* The browser's own list of libraries, unseen over the whole circle. */
  .bm select {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    min-height: 0;
    padding: 0;
    overflow: hidden;
    border-radius: 50%;
    opacity: 0;
    cursor: pointer;
  }
  .download-circle :global(.download) {
    width: 100%;
    height: 100%;
    border-radius: 50%;
  }
  .download-circle :global(.download:not(.failed)) {
    color: var(--text);
  }
  .download-circle :global(.download:hover:not(:disabled)) {
    background: none;
  }
  .download-circle :global(.download:focus-visible) {
    outline-offset: -2px;
  }
  .more > :global(svg) {
    transition: transform 240ms;
  }
  /* White while open, like Play; the focus ring then goes outside, where it still shows. */
  .more[aria-expanded="true"] {
    background: var(--accent);
    color: var(--accent-ink);
  }
  .more[aria-expanded="true"]:hover {
    background: var(--accent-strong);
  }
  .more[aria-expanded="true"]:focus-visible {
    outline-offset: 2px;
  }
  .more[aria-expanded="true"] > :global(svg) {
    transform: rotate(90deg);
  }
  .badge {
    position: absolute;
    top: -2px;
    right: -2px;
    display: grid;
    place-items: center;
    width: 20px;
    height: 20px;
    border-radius: 50%;
    background: var(--on-image);
    color: var(--accent-ink);
  }
  /* On a phone the circles open to the left of "…", which stays put while Play narrows. */
  .more-group {
    display: flex;
    flex-direction: row-reverse;
  }
  .tray {
    display: flex;
    justify-content: flex-end;
    width: 0;
    overflow: hidden;
    /* Closed, the circles can't be focused or read. */
    visibility: hidden;
    transition:
      width 240ms ease,
      visibility 240ms;
  }
  .tray.open {
    /* A circle and its 12 of space each. */
    width: calc(var(--count) * 64px);
    visibility: visible;
  }
  .circles {
    display: flex;
    flex-direction: row-reverse;
    flex-shrink: 0;
    gap: 12px;
    padding-right: 12px;
  }
  /* Three circles and Play don't fit the narrowest phones at the usual spacing. */
  @media (max-width: 339px) {
    .title-actions {
      gap: 8px;
    }
    .play {
      min-width: 44px;
      padding: 0 8px;
    }
    .circles {
      gap: 8px;
      padding-right: 8px;
    }
    .tray.open {
      width: calc(var(--count) * 60px);
    }
  }
  /* In a wide window they open to the right, so that nothing moves. */
  @media (min-width: 768px) {
    .nothing {
      text-align: left;
    }
    .play {
      flex: none;
      min-width: 200px;
      padding: 0 24px;
    }
    .more-group,
    .circles {
      flex-direction: row;
    }
    .tray {
      justify-content: flex-start;
    }
    .circles {
      padding: 0 0 0 12px;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .tray,
    .more > :global(svg) {
      transition: none;
    }
  }
</style>
