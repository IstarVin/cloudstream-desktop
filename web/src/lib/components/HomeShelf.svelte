<script lang="ts">
  import type { Snippet } from "svelte";
  import { ChevronLeft, ChevronRight } from "@lucide/svelte";

  let {
    title,
    href,
    children,
  }: {
    title: string;
    href?: string;
    children: Snippet;
  } = $props();

  const id = $props.id();
  let track: HTMLDivElement;
  let canBack = $state(false);
  let canForward = $state(false);

  function measure() {
    if (!track) return;
    canBack = track.scrollLeft > 2;
    canForward = track.scrollLeft + track.clientWidth < track.scrollWidth - 2;
  }
  function observe(element: HTMLDivElement) {
    track = element;
    const resize = new ResizeObserver(measure);
    resize.observe(element);
    const mutations = new MutationObserver(measure);
    mutations.observe(element, { childList: true, subtree: true });
    measure();
    return () => {
      resize.disconnect();
      mutations.disconnect();
    };
  }
  function scroll(direction: number) {
    track.scrollBy({
      left: direction * track.clientWidth * 0.85,
      behavior: matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth",
    });
  }
</script>

<section class="shelf" aria-labelledby="{id}-heading">
  <div class="heading">
    <h2 class="shelf-title" id="{id}-heading">{title}</h2>
    <div class="actions">
      {#if href}<a class="round all" {href} aria-label={`View all ${title}`}
          ><span>View all</span><ChevronRight size={18} aria-hidden="true" /></a
        >{/if}
      <div class="arrows">
        <button
          class="round"
          aria-label={`Scroll ${title} backward`}
          aria-controls="{id}-track"
          disabled={!canBack}
          onclick={() => scroll(-1)}><ChevronLeft size={18} aria-hidden="true" /></button
        >
        <button
          class="round"
          aria-label={`Scroll ${title} forward`}
          aria-controls="{id}-track"
          disabled={!canForward}
          onclick={() => scroll(1)}><ChevronRight size={18} aria-hidden="true" /></button
        >
      </div>
    </div>
  </div>
  <div class="scroll-x" id="{id}-track" onscroll={measure} {@attach observe}>
    {@render children()}
  </div>
</section>

<style>
  .heading {
    position: relative;
    /* The buttons reach a little below the heading, over the row's padding. */
    z-index: 1;
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 16px;
    margin-bottom: 10px;
  }
  .heading h2 {
    min-width: 0;
    margin: 0;
  }
  .actions,
  .arrows {
    display: flex;
    align-items: center;
    /* Keeps the touch targets of neighbours apart. */
    gap: 12px;
  }
  .actions {
    flex-shrink: 0;
    /* Taller than the heading's line, without making the heading taller. */
    margin-block: -4px;
  }
  .round {
    position: relative;
    display: grid;
    place-items: center;
    width: 32px;
    height: 32px;
    border-radius: var(--radius-lg);
    background: var(--surface-2);
    transition: background 160ms;
  }
  .all span {
    display: none;
  }
  /* Beside the scroll arrows, a chevron alone would look like one of them. */
  @media (min-width: 600px) {
    .all {
      display: flex;
      align-items: center;
      gap: 2px;
      width: auto;
      padding: 0 8px 0 14px;
      color: var(--muted);
      font-size: var(--fs-body-sm);
      font-weight: 600;
    }
    .all:hover {
      color: var(--text);
    }
    .all span {
      display: inline;
    }
  }
  /* A 44 touch target. */
  .round::after {
    content: "";
    position: absolute;
    inset: -6px;
  }
  .round:hover:not(:disabled) {
    background: var(--surface-3);
  }
  button:disabled {
    opacity: 0.3;
    cursor: default;
  }
  @media (max-width: 599px) {
    .arrows {
      display: none;
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .round {
      transition: none;
    }
  }
</style>
