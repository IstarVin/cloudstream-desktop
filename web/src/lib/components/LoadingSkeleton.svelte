<script lang="ts">
  import type { Snippet } from "svelte";
  import TileSkeleton from "./TileSkeleton.svelte";

  let {
    variant = "row",
    horizontal = false,
    showProviders = true,
    children,
  }: {
    variant?: "home" | "row" | "grid" | "title";
    horizontal?: boolean;
    showProviders?: boolean;
    /** A page's own arrangement of placeholders, in place of a row. */
    children?: Snippet;
  } = $props();
</script>

{#snippet cards()}
  <!-- Always scrolls, so that it keeps the room a scrollbar takes once the titles are in. -->
  <div class="scroll-x still" tabindex="-1">
    {#each Array(8) as _, i (i)}
      <TileSkeleton {horizontal} />
    {/each}
  </div>
{/snippet}

{#if variant === "title"}
  <div class="detail-loading" role="status" aria-label="Loading title">
    <div aria-hidden="true">
      <div class="title-hero">
        <div class="title-column">
          <div class="bone logo"></div>
          <div class="bone genres"></div>
        </div>
      </div>
      <div class="page below">
        <div class="buttons">
          <div class="bone play"></div>
          <div class="bone circle"></div>
        </div>
        <div class="facts"><div class="bone"></div></div>
        <div class="description">
          <div class="bone line"></div>
          <div class="bone line"></div>
          <div class="bone line short"></div>
          <div class="bone more"></div>
        </div>
        <div class="season">
          <div class="heading">
            <div class="bone shelf-name"></div>
            <div class="bone count"></div>
          </div>
          <div class="arrows">
            <div class="bone arrow"></div>
            <div class="bone arrow"></div>
          </div>
          <div class="scroll-x episode-row still" tabindex="-1">
            {#each Array(5) as _, i (i)}
              <div class="bone episode-card"></div>
            {/each}
          </div>
        </div>
      </div>
    </div>
    <span class="sr-only">Loading title…</span>
  </div>
{:else if variant === "home"}
  <div role="status" aria-label="Loading home">
    <div aria-hidden="true">
      {#if showProviders}
        <div class="source-row">
          <div class="bone source"></div>
        </div>
      {/if}
      {#each [0, 1] as shelf (shelf)}
        <div class="shelf">
          <div class="shelf-title"><div class="bone shelf-name"></div></div>
          {@render cards()}
        </div>
      {/each}
    </div>
    <span class="sr-only">Loading home…</span>
  </div>
{:else}
  <div role="status" aria-label="Loading titles">
    <div aria-hidden="true">
      {#if children}
        {@render children()}
      {:else if variant === "grid"}
        <div class={["poster-grid", { horizontal }]}>
          {#each Array(18) as _, i (i)}
            <TileSkeleton {horizontal} />
          {/each}
        </div>
      {:else}
        {@render cards()}
      {/if}
    </div>
    <span class="sr-only">Loading titles…</span>
  </div>
{/if}

<style>
  .bone {
    border-radius: var(--radius-sm);
  }
  .still {
    overflow-x: scroll;
    pointer-events: none;
    scrollbar-color: transparent transparent;
  }
  /* The pill of the source picker and its search. */
  .source-row {
    display: flex;
  }
  .source {
    width: calc(180px + var(--source-search-w));
    height: 48px;
    border-radius: var(--radius-full);
  }
  .shelf-name {
    width: 156px;
    height: 18px;
    margin: 3px 0;
  }
  /* The title page: where the logo, genres, buttons, facts, plot and cards come to stand, with the loaded page's
     heights for a long plot and one season of cards. The columns keep the margins from collapsing into each other. */
  .logo {
    width: 60%;
    height: 80px;
    margin: 0 auto;
  }
  .genres {
    width: 180px;
    height: 14px;
    margin: 11px auto 3px;
  }
  .below {
    padding-top: 0;
  }
  .buttons {
    display: flex;
    gap: 12px;
  }
  .play {
    flex: 1;
    height: 52px;
    border-radius: var(--radius-full);
  }
  .circle {
    width: 52px;
    height: 52px;
    flex-shrink: 0;
    border-radius: 50%;
  }
  .facts {
    display: flex;
    align-items: center;
    height: 24px;
    margin-top: 20px;
  }
  .facts .bone {
    width: 230px;
    max-width: 100%;
    height: 16px;
  }
  .description {
    display: flex;
    flex-direction: column;
    max-width: 640px;
    margin-top: 12px;
  }
  /* A line of text is 22 high. */
  .line {
    height: 12px;
    margin-block: 5px;
  }
  .line.short {
    width: 72%;
  }
  /* "Show more", 44 high and 2 below the plot. */
  .more {
    width: 84px;
    height: 14px;
    margin: 17px 0 15px;
  }
  .season {
    margin-top: 24px;
  }
  .heading {
    display: flex;
    flex-direction: column;
    align-items: flex-start;
  }
  /* The count's line of 19.5, 4 below the heading. */
  .count {
    width: 180px;
    height: 13.5px;
    margin: 7px 0 3px;
  }
  /* The line of the cards' arrows; phones have none, and the cards 10 below the heading. */
  .arrows {
    display: flex;
    justify-content: flex-end;
    gap: 12px;
    padding-block: 12px;
  }
  .arrow {
    width: 32px;
    height: 32px;
    border-radius: var(--radius-lg);
  }
  @media (max-width: 599px) {
    .source {
      width: 100%;
    }
    .arrows {
      padding: 0;
      margin-bottom: 10px;
    }
    .arrow {
      display: none;
    }
  }
  @media (min-width: 768px) {
    .logo {
      width: min(400px, 100%);
      height: 120px;
      margin: 0;
    }
    .genres {
      margin-inline: 0;
    }
    .play {
      flex: none;
      width: 200px;
    }
  }
  @media (max-height: 479px) {
    .logo {
      height: 56px;
    }
  }
</style>
