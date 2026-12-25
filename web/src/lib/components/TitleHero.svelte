<script lang="ts">
  import { typeLabel } from "../type-label";
  import type { Details } from "../types";

  /**
   * The title page's backdrop: the title's widest picture melting into the page, with its logo or name and its genres
   * at the bottom.
   */
  let {
    details,
    brand = $bindable(),
  }: {
    details: Details;
    /** The logo or name, for the header that takes over once it has scrolled away. */
    brand?: HTMLElement;
  } = $props();

  /** Pictures and logos that didn't load, so that the next one stands in. */
  let failed = $state<string[]>([]);
  let loadedLogo = $state("");

  const picture = $derived(
    [details.background, details.poster].find((p) => p && !failed.includes(p)),
  );
  /** A poster is all there is: a wide window blurs it and stands it sharp beside the name. */
  const posterOnly = $derived(!!picture && picture !== details.background);
  const logo = $derived(details.logo && !failed.includes(details.logo) ? details.logo : null);
  // The name stays until the logo is there, and is then left to screen readers.
  const logoShown = $derived(!!logo && loadedLogo === logo);
  const genres = $derived(details.tags.slice(0, 3).map(typeLabel).join(" · "));
</script>

<div class={["title-hero", { bare: !picture, "poster-only": posterOnly }]}>
  <div class="art">
    {#if picture}
      {#key picture}
        <div class="moving">
          <img
            src={picture}
            alt=""
            referrerpolicy="no-referrer"
            onerror={() => failed.push(picture)}
          />
        </div>
      {/key}
      <div class="side"></div>
      <div class="top"></div>
      <div class="melt"></div>
    {/if}
  </div>
  <div class="title-column content">
    {#if posterOnly}
      <img class="poster" src={picture} alt="" referrerpolicy="no-referrer" />
    {/if}
    <div class="text">
      <div class="brand" bind:this={brand}>
        <h1 class={[{ "sr-only": logoShown, long: details.name.length > 30 }]}>{details.name}</h1>
        {#if logo}
          {#key logo}
            <img
              class={["logo", { loading: !logoShown }]}
              src={logo}
              alt=""
              referrerpolicy="no-referrer"
              onload={() => (loadedLogo = logo)}
              onerror={() => failed.push(logo)}
            />
          {/key}
        {/if}
      </div>
      {#if genres}<div class="genres">{genres}</div>{/if}
    </div>
  </div>
</div>

<style>
  .bare {
    --hero-h: 240px;
  }
  /* The picture ends a pixel above the melt, so that no line of it shows where the page begins. */
  .art {
    position: absolute;
    inset: 0 0 1px;
    overflow: hidden;
    pointer-events: none;
  }
  .bare .art {
    background: linear-gradient(var(--surface-2), var(--bg));
  }
  .moving,
  .moving img,
  .side {
    position: absolute;
    inset: 0;
  }
  .moving img {
    width: 100%;
    height: 100%;
    object-fit: cover;
    object-position: center 20%;
  }
  .side {
    display: none;
  }
  .top {
    position: absolute;
    inset: 0 0 auto;
    height: 96px;
    background: linear-gradient(rgb(0 0 0 / 0.45), transparent);
  }
  .melt {
    position: absolute;
    inset: auto 0 0;
    height: min(320px, 75%);
    background: linear-gradient(
      transparent,
      color-mix(in srgb, var(--bg) 4%, transparent) 16%,
      color-mix(in srgb, var(--bg) 14%, transparent) 32%,
      color-mix(in srgb, var(--bg) 34%, transparent) 50%,
      color-mix(in srgb, var(--bg) 62%, transparent) 68%,
      color-mix(in srgb, var(--bg) 84%, transparent) 84%,
      var(--bg)
    );
  }
  .content {
    display: flex;
    align-items: flex-end;
    justify-content: center;
    gap: 24px;
    color: var(--on-image);
    text-align: center;
  }
  .text {
    flex: 1;
    min-width: 0;
  }
  .poster {
    display: none;
  }
  h1 {
    font-size: 38px;
    font-weight: 700;
    line-height: 42px;
    text-wrap: balance;
    overflow-wrap: anywhere;
  }
  h1.long {
    font-size: 28px;
    line-height: 32px;
  }
  .logo {
    display: block;
    max-width: 60%;
    max-height: 80px;
    margin: 0 auto;
  }
  /* Out of sight and out of the way until it has loaded. */
  .logo.loading {
    position: absolute;
    visibility: hidden;
  }
  .genres {
    margin-top: 8px;
    font-size: var(--fs-body);
    line-height: 20px;
    color: rgb(255 255 255 / 0.8);
  }
  @media (max-width: 767px) {
    h1:not(.sr-only) {
      display: -webkit-box;
      -webkit-line-clamp: 3;
      line-clamp: 3;
      -webkit-box-orient: vertical;
      overflow: hidden;
    }
  }
  @media (min-width: 768px) {
    .content {
      text-align: left;
    }
    .side {
      display: block;
      background: linear-gradient(
        90deg,
        color-mix(in srgb, var(--bg) 75%, transparent),
        transparent 60%
      );
    }
    .logo {
      max-width: min(400px, 100%);
      max-height: 120px;
      margin: 0;
    }
    /* The blurred poster is dim enough; with the scrim too it is all but black. */
    .poster-only .side {
      display: none;
    }
    .poster-only .moving img {
      filter: blur(40px);
      opacity: 0.5;
      /* A blur fades at the edges; this keeps them outside the box. */
      transform: scale(1.2);
    }
    .poster {
      display: block;
      width: 160px;
      aspect-ratio: 0.675;
      flex-shrink: 0;
      object-fit: cover;
      border-radius: var(--radius);
    }
  }
  @media (max-height: 479px) {
    h1,
    h1.long {
      font-size: 28px;
      line-height: 32px;
    }
    .logo {
      max-height: 56px;
    }
  }
  /* The picture follows at half the page's speed, inside its box. */
  @supports (animation-timeline: scroll()) {
    @media (prefers-reduced-motion: no-preference) {
      .moving {
        animation-name: half-speed;
        /* The scroll sets the pace, but Firefox wants a duration. */
        animation-duration: 1ms;
        animation-timing-function: linear;
        animation-fill-mode: both;
        animation-timeline: scroll(root);
        animation-range: 0px var(--hero-h);
      }
    }
  }
  @keyframes half-speed {
    to {
      transform: translateY(calc(var(--hero-h) / 2));
    }
  }
</style>
