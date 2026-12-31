<script lang="ts">
  import type { Snippet } from "svelte";
  import { ChevronRight } from "@lucide/svelte";
  import { ScrollRow } from "../scroll-row.svelte";
  import ScrollArrows from "./ScrollArrows.svelte";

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
  const row = new ScrollRow();
</script>

<section class="shelf" aria-labelledby="{id}-heading">
  <div class="heading">
    <h2 class="shelf-title" id="{id}-heading">
      <!-- Out of the tab order: "View all" beside it goes to the same place. -->
      {#if href}<a {href} tabindex="-1">{title}</a>{:else}{title}{/if}
    </h2>
    <div class="actions">
      {#if href}<a class="shelf-button lit-edge all" {href} aria-label={`View all ${title}`}
          ><span>View all</span><ChevronRight size={18} aria-hidden="true" /></a
        >{/if}
      <ScrollArrows {row} name={title} controls="{id}-track" />
    </div>
  </div>
  <div class="scroll-x" id="{id}-track" onscroll={row.measure} {@attach row.observe}>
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
  /* A taller target than the line of words, without making the heading taller. */
  .heading h2 a {
    padding-block: 10px;
  }
  .actions {
    display: flex;
    align-items: center;
    /* Keeps the touch targets of neighbours apart. */
    gap: 12px;
    flex-shrink: 0;
    /* Taller than the heading's line, without making the heading taller. */
    margin-block: -4px;
  }
  .all span {
    display: none;
  }
  /* Alone in its circle, the chevron leans toward its point, as the scroll arrows' do. */
  .all :global(svg) {
    translate: 1px;
  }
  /* Beside the scroll arrows it is words alone: with their fill or a chevron it would look like one of them. */
  @media (min-width: 600px) {
    .actions .all {
      width: auto;
      padding: 0 8px;
      background: none;
      color: var(--muted);
      font-size: var(--fs-body-sm);
      font-weight: 600;
    }
    .actions .all::before {
      display: none;
    }
    .actions .all:hover {
      background: none;
      color: var(--text);
    }
    .all span {
      display: inline;
    }
    .all :global(svg) {
      display: none;
    }
  }
</style>
