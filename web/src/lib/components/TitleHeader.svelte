<script lang="ts">
  /**
   * Where the navigation is at the bottom: a glass header with the logo or name, once those on the backdrop have
   * scrolled under it. The page's heading says the same, so screen readers don't get this one.
   */
  let {
    name,
    logo,
    watch,
  }: {
    name: string;
    logo: string | null;
    /** The logo or name on the backdrop. */
    watch: HTMLElement | undefined;
  } = $props();

  let bar = $state<HTMLElement>();
  let shown = $state(false);
  let failed = $state("");

  $effect(() => {
    if (!watch || !bar) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        // Gone past the top, not merely below a short window.
        shown =
          !entry.isIntersecting && entry.boundingClientRect.top < (entry.rootBounds?.top ?? 0);
      },
      { rootMargin: `-${bar.offsetHeight}px 0px 0px 0px` },
    );
    observer.observe(watch);
    return () => observer.disconnect();
  });
</script>

<div class={["title-bar", { shown }]} bind:this={bar} aria-hidden="true">
  {#if logo && logo !== failed}
    <img src={logo} alt="" referrerpolicy="no-referrer" onerror={() => (failed = logo)} />
  {:else}
    <span>{name}</span>
  {/if}
</div>

<style>
  .title-bar {
    position: fixed;
    inset: 0 0 auto;
    /* Under the Back and cast buttons. */
    z-index: 20;
    display: flex;
    align-items: center;
    justify-content: center;
    height: calc(56px + env(safe-area-inset-top, 0px));
    /* Clear of the button in each corner. */
    padding: env(safe-area-inset-top, 0px) 64px 0;
    /* Glass, so that the page's glow goes on under it. */
    background: color-mix(in srgb, var(--bg) 88%, transparent);
    -webkit-backdrop-filter: blur(24px);
    backdrop-filter: blur(24px);
    opacity: 0;
    visibility: hidden;
    transform: translateY(-8px);
    transition:
      opacity 100ms,
      transform 100ms,
      visibility 100ms;
  }
  .shown {
    opacity: 1;
    visibility: visible;
    transform: none;
    transition-duration: 150ms;
  }
  img {
    max-width: 50%;
    max-height: 28px;
  }
  span {
    overflow: hidden;
    font-size: var(--fs-body-lg);
    font-weight: 600;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  /* The navigation is at the top here. Only out of sight: its height is still measured. */
  @media (min-width: 900px) {
    .title-bar {
      visibility: hidden;
    }
  }
  /* What is scrolled to, or takes the focus, stops below it. */
  @media (max-width: 899px) {
    :global(html:has(.title-bar)) {
      scroll-padding-top: calc(64px + env(safe-area-inset-top, 0px));
    }
  }
</style>
