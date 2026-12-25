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
  <div class="page detail-loading" role="status" aria-label="Loading title">
    <div aria-hidden="true">
      <div class="bone back"></div>
      <div class="detail-head">
        <div class="bone detail-poster"></div>
        <div class="detail-info">
          <div class="bone title"></div>
          <div class="bone facts"></div>
          <div class="bone tags"></div>
          <div class="buttons">
            <div class="bone button"></div>
            <div class="bone button secondary"></div>
          </div>
        </div>
      </div>
      <div class="description">
        <div class="bone line"></div>
        <div class="bone line short"></div>
      </div>
      <div class="bone heading"></div>
      {@render cards()}
    </div>
    <span class="sr-only">Loading title…</span>
  </div>
{:else if variant === "home"}
  <div role="status" aria-label="Loading home">
    <div aria-hidden="true">
      {#if showProviders}<div class="bone source"></div>{/if}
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
  .buttons {
    display: flex;
    gap: 8px;
  }
  /* As tall as the source picker's button. */
  .source {
    width: min(100%, 360px);
    height: 64px;
    border-radius: var(--radius);
  }
  .shelf-name {
    width: 156px;
    height: 18px;
    margin: 3px 0;
  }
  .heading {
    width: 156px;
    height: 20px;
    margin: 32px 0 16px;
  }
  .back {
    width: 40px;
    height: 40px;
    border-radius: 50%;
    margin-bottom: 24px;
  }
  .detail-head {
    display: flex;
    gap: 28px;
    align-items: center;
  }
  .detail-poster {
    width: 112px;
    aspect-ratio: 2 / 3;
    border-radius: var(--radius);
    flex-shrink: 0;
  }
  .detail-info {
    flex: 1;
    min-width: 0;
  }
  .title {
    width: min(75%, 360px);
    height: 38px;
  }
  .facts {
    width: min(55%, 230px);
    height: 13px;
    margin-top: 14px;
  }
  .tags {
    width: min(65%, 280px);
    height: 13px;
    margin-top: 10px;
  }
  .buttons {
    margin-top: 18px;
  }
  .button {
    width: 120px;
    height: 44px;
    border-radius: var(--radius-control);
  }
  .button.secondary {
    width: 150px;
  }
  .description {
    max-width: 75ch;
    margin-top: 28px;
  }
  .line {
    width: 100%;
    height: 13px;
    margin-top: 10px;
  }
  .line.short {
    width: 72%;
  }
  @media (max-width: 599px) {
    .source {
      width: 100%;
      height: 56px;
    }
    .detail-head {
      align-items: flex-start;
      gap: 16px;
    }
    .detail-poster {
      width: 86px;
    }
    .title {
      height: 28px;
      width: 85%;
    }
    .button {
      width: 90px;
    }
    .button.secondary {
      width: 110px;
    }
  }
  @media (min-width: 900px) {
    .detail-poster {
      width: 208px;
    }
  }
</style>
