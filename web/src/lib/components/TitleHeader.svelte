<script lang="ts">
  /**
   * Where the navigation is at the bottom: the logo or name on the backdrop shrinks and moves into a glass header as
   * the page scrolls, in step with it. With reduced motion the header comes in once they have scrolled under it. The
   * page's heading says the same, so screen readers don't get this one.
   */
  import { MediaQuery } from "svelte/reactivity";
  import { drive, type Flight, flightOf } from "../title-flight";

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

  /** From 900px the navigation is at the top, and there is no header. */
  const narrow = new MediaQuery("max-width: 899px");
  const still = new MediaQuery("prefers-reduced-motion: reduce");

  let bar = $state<HTMLElement>();
  let glass = $state<HTMLElement>();
  let line = $state<HTMLElement>();
  let flyer = $state<HTMLElement>();
  let shown = $state(false);
  let failed = $state("");
  let flight = $state.raw<Flight>();

  // Where the logo or name is, measured again when it or what is above it changes.
  $effect(() => {
    const brand = watch;
    if (!brand || !bar || !line || !narrow.current || still.current) return;
    const header = bar;
    const title = line;
    let last = "";
    const measure = () => {
      const next = flightOf(brand, header, title);
      const key = JSON.stringify(next);
      if (key === last) return;
      last = key;
      flight = next;
    };
    const resize = new ResizeObserver(measure);
    resize.observe(brand);
    resize.observe(document.body);
    resize.observe(header);
    // The logo takes the name's place by its class, which needn't change any size.
    const mutation = new MutationObserver(measure);
    mutation.observe(brand, { subtree: true, childList: true, attributeFilter: ["class", "src"] });
    void document.fonts.ready.then(measure);
    return () => {
      resize.disconnect();
      mutation.disconnect();
      flight = undefined;
    };
  });

  // The flight itself: the copy here stands in for the one on the backdrop, at every point of the scroll.
  $effect(() => {
    const brand = watch;
    if (!flight || !brand || !flyer || !glass || !line) return;
    const { x, distance, scale, wrapped } = flight;
    const end = `translate(${x}px, ${-distance}px) scale(${scale})`;
    // The glass comes in as what follows the backdrop gets near it.
    const near = Math.max(0, distance - 64);
    const stops = [drive(flyer, { transform: ["none", end] }, 0, distance)];
    stops.push(drive(glass, { opacity: [0, 1] }, near, distance));
    if (wrapped) {
      // A name on more than one line gives way to the header's single one: gone before that comes, or both show at once.
      const middle = (near + distance) / 2;
      stops.push(drive(flyer, { opacity: [1, 0] }, near, middle));
      stops.push(drive(line, { opacity: [0, 1] }, middle, distance));
    }
    brand.style.opacity = "0";
    return () => {
      brand.style.opacity = "";
      for (const stop of stops) stop();
    };
  });

  // Without the flight, the header comes in whole.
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

<div
  class={["title-bar", { shown, flying: flight, wrapped: flight?.wrapped }]}
  bind:this={bar}
  aria-hidden="true"
>
  <div class="glass" bind:this={glass}></div>
  <div class="line" bind:this={line}>
    {#if logo && logo !== failed}
      <img src={logo} alt="" referrerpolicy="no-referrer" onerror={() => (failed = logo)} />
    {:else}
      <span>{name}</span>
    {/if}
  </div>
  {#if flight}
    {#key flight}
      {#if flight.logo}
        <img
          class="flyer"
          bind:this={flyer}
          src={flight.logo}
          alt=""
          referrerpolicy="no-referrer"
          style={flight.style}
        />
      {:else}
        <span class="flyer" bind:this={flyer} style={flight.style}>{flight.name}</span>
      {/if}
    {/key}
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
    visibility: hidden;
    pointer-events: none;
    transition: visibility 100ms;
  }
  /* Glass, so that the page's glow goes on under it. */
  .glass {
    position: absolute;
    inset: 0;
    background: color-mix(in srgb, var(--bg) 88%, transparent);
    -webkit-backdrop-filter: blur(24px);
    backdrop-filter: blur(24px);
  }
  .line {
    position: relative;
    display: flex;
    justify-content: center;
    min-width: 0;
    font-size: var(--fs-body-lg);
    font-weight: 600;
  }
  .glass,
  .line {
    opacity: 0;
    transform: translateY(-8px);
    transition:
      opacity 100ms,
      transform 100ms;
  }
  .shown {
    visibility: visible;
    pointer-events: auto;
    transition-duration: 150ms;
  }
  .shown .glass,
  .shown .line {
    opacity: 1;
    transform: none;
    transition-duration: 150ms;
  }
  /* The scroll moves and fades these, so nothing eases behind it. */
  .flying {
    visibility: visible;
    transition: none;
  }
  .flying .glass,
  .flying .line {
    transform: none;
    transition: none;
  }
  .flying .glass,
  .flying .line {
    opacity: 0;
  }
  .line img {
    max-width: 100%;
    max-height: 28px;
  }
  .line span {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  /* Laid out where the one on the backdrop is, which lets presses through to it. */
  .flyer {
    position: absolute;
    display: block;
    color: var(--on-image);
    font-weight: 700;
    letter-spacing: -0.01em;
    text-wrap: balance;
    overflow: hidden;
    overflow-wrap: anywhere;
    pointer-events: none;
  }
  /* The navigation is at the top here. */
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
