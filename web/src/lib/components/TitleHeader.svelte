<script lang="ts">
  /**
   * Where the navigation is at the bottom: the logo or name on the backdrop scrolls with the page, and just before the
   * header would cover it, it jumps, shrinking, into a glass header. Scrolled back, it jumps down again. With reduced
   * motion the header comes in once they have scrolled under it. The page's heading says the same, so screen readers
   * don't get this one.
   */
  import { cubicOut } from "svelte/easing";
  import { Tween } from "svelte/motion";
  import { MediaQuery } from "svelte/reactivity";
  import { scrollY } from "svelte/reactivity/window";
  import { type Flight, flightOf } from "../title-flight";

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
  let line = $state<HTMLElement>();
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

  /** How far the copy is on its way into the header, from 0 to 1. */
  const jump = new Tween(0, { duration: 250, easing: cubicOut });
  const docked = $derived(!!flight && (scrollY.current ?? 0) > flight.start);
  let placed = false;

  $effect(() => {
    if (!flight) {
      placed = false;
      return;
    }
    // A page that opens already scrolled has it there, without a jump.
    void jump.set(docked ? 1 : 0, placed ? undefined : { duration: 0 });
    placed = true;
  });

  const progress = $derived(flight ? jump.current : 0);
  // The copy here stands in for the one on the backdrop from when it jumps until it is back.
  const away = $derived(progress > 0);

  /** Between the one on the backdrop, followed no further than to the header's foot, and its place in the header. */
  const pose = $derived.by(() => {
    if (!flight) return "";
    const { x, distance, scale, start, wrapped } = flight;
    const from = -Math.min(scrollY.current ?? 0, start);
    const y = from + (-distance - from) * progress;
    return [
      `transform:translate(${x * progress}px, ${y}px) scale(${1 + (scale - 1) * progress})`,
      // A name on more than one line is gone before the header's single one comes, or both show at once.
      `opacity:${wrapped ? Math.max(0, 1 - progress * 2) : 1}`,
      `visibility:${away ? "visible" : "hidden"}`,
    ].join(";");
  });

  $effect(() => {
    const brand = watch;
    if (!brand || !away) return;
    brand.style.opacity = "0";
    return () => {
      brand.style.opacity = "";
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
  class={["title-bar", { shown: flight ? docked : shown, flying: flight }]}
  bind:this={bar}
  aria-hidden="true"
>
  <div class="glass" style:opacity={flight ? progress : undefined}></div>
  <div
    class="line"
    bind:this={line}
    style:opacity={flight ? (flight.wrapped ? Math.max(0, progress * 2 - 1) : 0) : undefined}
  >
    {#if logo && logo !== failed}
      <img src={logo} alt="" referrerpolicy="no-referrer" onerror={() => (failed = logo)} />
    {:else}
      <span>{name}</span>
    {/if}
  </div>
  {#if flight}
    {#if flight.logo}
      <img
        class="flyer"
        src={flight.logo}
        alt=""
        referrerpolicy="no-referrer"
        style="{flight.style};{pose}"
      />
    {:else}
      <span class="flyer" style="{flight.style};{pose}">{flight.name}</span>
    {/if}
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
  /* The jump moves and fades these, so nothing eases behind it. */
  .flying {
    visibility: visible;
    transition: none;
  }
  .flying .glass,
  .flying .line {
    transform: none;
    transition: none;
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
