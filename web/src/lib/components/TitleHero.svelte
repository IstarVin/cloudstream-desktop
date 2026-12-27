<script lang="ts">
  import Glow from "./Glow.svelte";
  import HeroScrims from "./HeroScrims.svelte";
  import LogoOrName from "./LogoOrName.svelte";
  import PosterViewer from "./PosterViewer.svelte";
  import { isLandscape } from "../home-hero";
  import { typeLabel } from "../type-label";
  import type { Details } from "../types";

  /**
   * The title page's backdrop: the title's widest picture melting into the page, with its logo or name and its genres
   * at the bottom. The same picture, blurred, gives the whole page its colour.
   */
  let {
    details,
    brand = $bindable(),
  }: {
    details: Details;
    /** The logo or name, for the header that takes over once it has scrolled away. */
    brand?: HTMLElement;
  } = $props();

  /** Pictures that didn't load, so that the next one stands in. */
  let failed = $state<string[]>([]);
  /** The picture that has arrived, for the glow. */
  let loaded = $state<string>();
  /** The picture that turned out to be a landscape one. */
  let landscape = $state<string>();
  /** The poster is open over the window. */
  let viewing = $state(false);

  const picture = $derived(
    [details.background, details.poster].find((p) => p && !failed.includes(p)),
  );
  /**
   * An upright poster is all there is: a wide window blurs it and stands it sharp beside the name. A landscape one is
   * as good as a backdrop, but its shape is only known once it has loaded.
   */
  const posterOnly = $derived(!!picture && picture !== details.background && picture !== landscape);
  const genres = $derived(details.tags.slice(0, 3).map(typeLabel).join(" · "));
</script>

<Glow picture={loaded} />
<div class={["title-hero", { bare: !picture, "poster-only": posterOnly }]}>
  <div class="art hero-art">
    {#if picture}
      {#key picture}
        <div class="hero-picture">
          <img
            src={picture}
            alt=""
            referrerpolicy="no-referrer"
            onload={(e) => {
              if (isLandscape(e.currentTarget as HTMLImageElement)) landscape = picture;
              loaded = picture;
            }}
            onerror={() => failed.push(picture)}
          />
        </div>
      {/key}
      <HeroScrims />
    {/if}
  </div>
  <div class="title-column content">
    {#if posterOnly}
      <!-- Its place is held, but it isn't shown before its shape is known. -->
      <button
        class={["poster", { waiting: loaded !== picture }]}
        aria-label="View poster"
        onclick={() => (viewing = true)}
      >
        <img src={picture} alt="" referrerpolicy="no-referrer" />
      </button>
    {/if}
    <div class="text">
      <div class="brand" bind:this={brand}>
        <LogoOrName name={details.name} logo={details.logo} heading />
      </div>
      {#if genres}<div class="genres">{genres}</div>{/if}
    </div>
  </div>
</div>
{#if viewing && picture}
  <PosterViewer src={picture} name={details.name} onclose={() => (viewing = false)} />
{/if}

<style>
  .bare {
    --hero-h: 240px;
  }
  .bare .art {
    mask-image: none;
    background: linear-gradient(var(--surface-2), var(--bg));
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
  .genres {
    margin-top: 8px;
    font-size: var(--fs-body);
    line-height: 20px;
    color: rgb(255 255 255 / 0.8);
  }
  @media (min-width: 768px) {
    .content {
      text-align: left;
    }
    /* The blurred poster is dim enough; with the scrim too it is all but black. */
    .poster-only :global(.side) {
      display: none;
    }
    .poster-only .hero-picture img {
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
      padding: 0;
      overflow: hidden;
      border: 0;
      border-radius: var(--radius);
      background: none;
      cursor: zoom-in;
    }
    .poster img {
      display: block;
      width: 100%;
      height: 100%;
      object-fit: cover;
    }
    .poster.waiting {
      visibility: hidden;
    }
  }
</style>
