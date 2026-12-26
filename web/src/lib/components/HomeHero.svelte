<script lang="ts">
  import { titleHref } from "#lib/api";
  import { homePagesOptions, loadDetails } from "#lib/home";
  import {
    hasBackdrops,
    heroCandidates,
    heroHeight,
    heroKey,
    heroMeta,
    keyStep,
    noteBackdrops,
    readBare,
    saveBare,
    stepPage,
    swipeStep,
  } from "#lib/home-hero";
  import { sources } from "#lib/sources.svelte";
  import type { Details, HomeSection, SearchItem } from "#lib/types";
  import { webPlayer } from "#lib/web-player.svelte";
  import { createInfiniteQuery, useQueryClient } from "@tanstack/svelte-query";
  import { onMount, untrack } from "svelte";
  import { MediaQuery } from "svelte/reactivity";
  import HeroScrims from "./HeroScrims.svelte";
  import LogoOrName from "./LogoOrName.svelte";

  let {
    source,
    section,
    failed,
    shown = $bindable(),
  }: {
    /** The chosen source; unknown only while the sources load for the first time. A new source needs a new hero. */
    source: string | undefined;
    /** Its first section, once the sections have loaded. */
    section: HomeSection | undefined;
    /** The sections failed to load, or there are none. */
    failed: boolean;
    /** Whether the hero or its placeholder takes its room on the page. */
    shown: boolean;
  } = $props();

  const client = useQueryClient();

  // Gone for as long as Home stays open: what turns up later must not push the page down. A source without backdrops
  // starts out so, and is still asked, in case it has some by now.
  let gone = $state(untrack(() => !!source && readBare().includes(source)));
  $effect.pre(() => {
    shown = !gone;
  });

  // Only reads what the first section's row has loaded.
  const row = createInfiniteQuery(() => ({
    ...homePagesOptions(source ?? "", section?.index ?? 0),
    enabled: false,
  }));
  const first = $derived(section ? heroCandidates(row.data?.pages[0]) : []);
  /** Kept as first seen, so that a reloaded row doesn't change the hero under the viewer. */
  let candidates = $state.raw<SearchItem[]>([]);
  $effect(() => {
    if (!candidates.length && first.length) candidates = first;
  });

  /** Each candidate's details, or null where they failed. */
  let found = $state.raw<Record<string, Details | null>>({});
  let pictures = $state<Record<string, "ready" | "failed">>({});

  // What has been asked for stays in the cache for the title page.
  $effect(() => {
    const items = candidates;
    return untrack(() =>
      loadDetails(client, items, (item, details) => {
        found = { ...found, [heroKey(item)]: details };
      }),
    );
  });

  $effect(() => {
    if (!source) return;
    const has = hasBackdrops(candidates.map((c) => found[heroKey(c)]));
    if (has !== undefined) saveBare(noteBackdrops(readBare(), source, has));
  });

  const pictured = $derived(
    candidates.flatMap((item) => {
      const key = heroKey(item);
      const details = found[key];
      return details?.background && pictures[key] !== "failed"
        ? [{ key, item, details, background: details.background }]
        : [];
    }),
  );
  /** Those whose picture has loaded, so that no page turns to an empty box. */
  const pages = $derived(pictured.filter((p) => pictures[p.key] === "ready"));
  const ready = $derived(pages.length > 0);

  const unusable = $derived(
    failed ||
      // The row's own failure, not one left in the cache from before it is asked again.
      (!!section && row.isError && row.isFetchedAfterMount && !row.data) ||
      (!!section && !!row.data && !first.length && !candidates.length) ||
      (candidates.length > 0 &&
        !pictured.length &&
        candidates.every((c) => found[heroKey(c)] !== undefined)),
  );
  $effect(() => {
    if (unusable && !ready) gone = true;
  });
  onMount(() => {
    const timeout = setTimeout(() => {
      if (!ready) gone = true;
    }, 6000);
    return () => clearTimeout(timeout);
  });

  /** The page being shown, by title: others join around it. */
  let openKey = $state("");
  const open = $derived(openKey ? (pages.find((p) => p.key === openKey) ?? pages[0]) : undefined);
  // The row's first title leads, so the others give it a moment to load before one of them opens instead.
  let waited = $state(false);
  $effect(() => {
    if (!ready || waited) return;
    const timeout = setTimeout(() => (waited = true), 600);
    return () => clearTimeout(timeout);
  });
  /** Nothing before the first ready page can still turn up. */
  const settled = $derived.by(() => {
    if (!ready) return false;
    for (const item of candidates) {
      const key = heroKey(item);
      if (key === pages[0].key) return true;
      if (found[key] === undefined || (found[key]?.background && pictures[key] !== "failed"))
        return false;
    }
    return true;
  });
  $effect(() => {
    if (!openKey && ready && (settled || waited)) openKey = pages[0].key;
  });

  /** The viewer has turned a page, so it no longer turns by itself. */
  let manual = $state(false);
  function show(key: string) {
    if (!open || key === open.key) return;
    openKey = key;
    manual = true;
  }
  const after = (from: string, step: number) =>
    stepPage(
      pages.map((p) => p.key),
      from,
      step,
    );

  let hovered = $state(false);
  let focused = $state(false);
  let inView = $state(false);
  let hidden = $state(document.hidden);
  const stillness = new MediaQuery("prefers-reduced-motion: reduce");
  const turning = $derived(
    !gone &&
      pages.length > 1 &&
      !manual &&
      !hovered &&
      !focused &&
      inView &&
      !hidden &&
      !stillness.current &&
      !sources.open &&
      !(webPlayer.open && !webPlayer.minimized),
  );
  const openedKey = $derived(open?.key);
  $effect(() => {
    // A new page gets its own eight seconds.
    const from = openedKey;
    if (!turning || !from) return;
    const timeout = setTimeout(() => (openKey = after(from, 1)), 8000);
    return () => clearTimeout(timeout);
  });

  function watch(element: HTMLElement) {
    const observer = new IntersectionObserver(
      ([entry]) => (inView = entry.intersectionRatio >= 0.5),
      { threshold: [0, 0.5] },
    );
    observer.observe(element);
    return () => observer.disconnect();
  }

  const rtl = (element: Element) => getComputedStyle(element).direction === "rtl";

  let start: { id: number; x: number; y: number } | null = null;
  /** The last drag turned the page, so the click that ends it opens nothing. */
  let swiped = false;
  function press(e: PointerEvent) {
    if (!e.isPrimary || e.button !== 0) return;
    swiped = false;
    start = { id: e.pointerId, x: e.clientX, y: e.clientY };
  }
  function release(e: PointerEvent & { currentTarget: Element }) {
    if (!start || start.id !== e.pointerId) return;
    const step = swipeStep(e.clientX - start.x, e.clientY - start.y, rtl(e.currentTarget));
    start = null;
    if (!step || !open) return;
    swiped = true;
    show(after(open.key, step));
  }
  function arrow(e: KeyboardEvent & { currentTarget: Element }) {
    if (e.altKey || e.ctrlKey || e.metaKey || e.shiftKey || !open || pages.length < 2) return;
    const step = keyStep(e.key, rtl(e.currentTarget));
    if (!step) return;
    e.preventDefault();
    show(after(open.key, step));
  }

  let width = $state(window.innerWidth);
  let screenHeight = $state(window.innerHeight);
  let bottomBar = $state(0);
  const height = $derived(heroHeight(width, screenHeight, bottomBar));
</script>

<svelte:window bind:innerWidth={width} />
<svelte:document onvisibilitychange={() => (hidden = document.hidden)} />

{#if !gone}
  <!-- Measure the small viewport and the room the navigation takes, which only the stylesheet knows. -->
  <div class="probe screen" bind:clientHeight={screenHeight}></div>
  <div class="probe bar" bind:clientHeight={bottomBar}></div>
  <div
    class="title-hero home-hero"
    style:--hero-h="{height}px"
    role={open ? "group" : undefined}
    aria-label={open ? "Featured" : undefined}
    {@attach watch}
    onpointerenter={() => (hovered = true)}
    onpointerleave={() => (hovered = false)}
    onpointerdown={press}
    onpointerup={release}
    onpointercancel={() => (start = null)}
    onkeydown={arrow}
    onfocusin={() => (focused = true)}
    onfocusout={(e) => {
      if (!e.currentTarget.contains(e.relatedTarget as Node | null)) focused = false;
    }}
  >
    <div class="hero-art">
      <div class="hero-picture">
        {#each pictured as p (p.key)}
          <img
            class={{ open: p.key === open?.key }}
            src={p.background}
            alt=""
            draggable="false"
            referrerpolicy="no-referrer"
            onload={() => (pictures[p.key] = "ready")}
            onerror={() => (pictures[p.key] = "failed")}
          />
        {/each}
      </div>
      {#if open}
        <HeroScrims />
      {:else}
        <div class="bone placeholder"></div>
      {/if}
    </div>
    {#if open}
      <a
        class="link"
        href={titleHref(open.item.provider, open.item.url)}
        aria-label={open.details.name}
        draggable="false"
        onclickcapture={(e) => {
          // A click from the keyboard has no count, and is never the end of a drag.
          if (swiped && e.detail) e.preventDefault();
        }}
      ></a>
      <div class="title-column words">
        <!-- Every page's words lie on each other: logos load ahead, and the dots stay put. -->
        <div class="slides">
          {#each pages as p (p.key)}
            {@const meta = heroMeta(p.details)}
            <div class={["slide", { open: p.key === open.key }]}>
              <!-- The link already has the name. -->
              <div aria-hidden="true">
                <LogoOrName name={p.details.name} logo={p.details.logo} />
              </div>
              {#if meta}<div class="meta">{meta}</div>{/if}
            </div>
          {/each}
        </div>
        {#if pages.length > 1}
          <div class="dots">
            {#each pages as p (p.key)}
              <button
                class={["dot", { open: p.key === open.key }]}
                aria-label="Show {p.details.name}"
                aria-current={p.key === open.key ? "true" : undefined}
                onclick={() => show(p.key)}><span></span></button
              >
            {/each}
          </div>
        {/if}
      </div>
    {/if}
  </div>
{/if}

<style>
  .probe {
    position: fixed;
    top: 0;
    width: 0;
    visibility: hidden;
    pointer-events: none;
  }
  .screen {
    height: 100vh;
    height: 100svh;
  }
  .bar {
    height: calc(var(--nav-h) + var(--safe-b));
  }
  .home-hero {
    --pace: 0.3;
    overflow: hidden;
    /* Sideways drags turn the page; up and down still scroll it. */
    touch-action: pan-y pinch-zoom;
    user-select: none;
  }
  .hero-picture {
    isolation: isolate;
  }
  /* The new picture fades in over the old one, which stays until it is covered. */
  .hero-picture img {
    opacity: 0;
    transition: opacity 0s 600ms;
  }
  .hero-picture img.open {
    z-index: 1;
    opacity: 1;
    transition: opacity 600ms;
  }
  .placeholder {
    position: absolute;
    inset: 0;
    border-radius: 0 0 28px 28px;
  }
  .link {
    position: absolute;
    inset: 0;
  }
  /* Inside the box, which would cut off a ring around it. */
  .link:focus-visible {
    outline: 2px solid var(--accent);
    outline-offset: -4px;
  }
  /* Presses go through to the link, all but those on a dot. */
  .words {
    color: var(--on-image);
    text-align: center;
    pointer-events: none;
  }
  .slides {
    display: grid;
    grid-template-columns: minmax(0, 1fr);
  }
  .slide {
    grid-area: 1 / 1;
    align-self: end;
    visibility: hidden;
  }
  .slide.open {
    visibility: visible;
  }
  /* At every width, so that a long name that turns up late doesn't make the hero taller. */
  .slide :global(.name:not(.sr-only)) {
    display: -webkit-box;
    -webkit-line-clamp: 3;
    line-clamp: 3;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  @media (max-height: 479px) {
    .slide :global(.name:not(.sr-only)) {
      -webkit-line-clamp: 2;
      line-clamp: 2;
    }
  }
  .meta {
    margin-top: 8px;
    overflow: hidden;
    font-size: var(--fs-body);
    line-height: 20px;
    color: rgb(255 255 255 / 0.8);
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  /* The buttons reach 8 below their dots, which leaves those 16 above the foot, and 4 to each side. */
  .dots {
    display: flex;
    justify-content: center;
    margin: 4px -4px -8px;
  }
  .dot {
    display: grid;
    place-items: center;
    height: 24px;
    padding: 0 4px;
    border-radius: var(--radius-full);
    pointer-events: auto;
  }
  .dot span {
    width: 8px;
    height: 8px;
    border-radius: var(--radius-full);
    background: rgb(255 255 255 / 0.35);
    transition:
      width 250ms,
      background-color 250ms;
  }
  .dot.open span {
    width: 32px;
    background: var(--on-image);
  }
  .dot:focus-visible {
    outline: 2px solid var(--accent);
  }
  @media (min-width: 768px) {
    .words {
      text-align: start;
    }
    .dots {
      justify-content: flex-start;
    }
  }
  @media (min-width: 900px) {
    /* A wide window shows about half of the picture's height, and the faces are in the upper one. */
    .hero-picture img {
      object-position: center top;
    }
    /* The page puts the source and its search at the other end. */
    .words {
      padding-inline-end: calc(var(--gutter) + var(--source-w) + var(--source-search-w) + 40px);
    }
  }
</style>
