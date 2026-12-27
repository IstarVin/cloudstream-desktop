<script lang="ts">
  import { fade } from "svelte/transition";
  import { isLandscape } from "../../home-hero";
  import type { Details } from "../../types";

  /** Stands in for the picture before an episode's first one: the title's backdrop with its logo or name. */
  let {
    details,
    name,
    episode,
    message,
    quiet,
  }: {
    /** Not there yet while the title is being looked up. */
    details: Details | null;
    name: string;
    /** Which episode is on its way, such as "S1E1 · Chapter 1". */
    episode: string | null;
    message: string | null;
    /** Only the backdrop: the stream waits for Play, and the centre buttons stand where the logo would. */
    quiet: boolean;
  } = $props();

  /** Pictures and logos that didn't load, so that the next one stands in. */
  let failed = $state<string[]>([]);
  let loadedLogo = $state("");
  /** The picture that turned out to be a landscape one: a poster like that needs no blur. */
  let landscape = $state("");

  const picture = $derived(
    [details?.background, details?.poster].find((p) => p && !failed.includes(p)),
  );
  const logo = $derived(details?.logo && !failed.includes(details.logo) ? details.logo : null);
  const logoShown = $derived(!!logo && loadedLogo === logo);
</script>

<div class="loading" out:fade={{ duration: 250 }}>
  {#if picture}
    {#key picture}
      <img
        class={["backdrop", { poster: picture !== details?.background && picture !== landscape }]}
        src={picture}
        alt=""
        referrerpolicy="no-referrer"
        onload={(e) => {
          if (isLandscape(e.currentTarget as HTMLImageElement)) landscape = picture;
        }}
        onerror={() => failed.push(picture)}
      />
    {/key}
  {/if}
  <div class="shade"></div>
  <div class={["content", { quiet }]}>
    <div class="brand">
      {#if !logoShown}<div class="name">{name}</div>{/if}
      {#if logo}
        {#key logo}
          <img
            class={["logo", { waiting: !logoShown }]}
            src={logo}
            alt={name}
            referrerpolicy="no-referrer"
            onload={() => (loadedLogo = logo)}
            onerror={() => failed.push(logo)}
          />
        {/key}
      {/if}
    </div>
    {#if episode}<div class="episode">{episode}</div>{/if}
    <div class="status" aria-live="polite">
      <!-- Only with reduced motion, when the logo holds still. -->
      <div class="spinner"></div>
      {#if message}<span>{message}</span>{/if}
    </div>
  </div>
</div>

<style>
  .loading {
    position: absolute;
    inset: 0;
    overflow: hidden;
    background: #000;
    pointer-events: none;
  }
  .backdrop,
  .shade,
  .content {
    position: absolute;
    inset: 0;
  }
  .backdrop {
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .backdrop.poster {
    filter: blur(40px);
    /* A blur fades at the edges; this keeps them outside the box. */
    transform: scale(1.2);
  }
  .shade {
    background: rgb(0 0 0 / 0.55);
  }
  /* The logo and what stands under it, centred together. */
  .content {
    display: flex;
    flex-direction: column;
    justify-content: center;
    gap: 8px;
    padding: 0 16px;
    text-align: center;
  }
  .quiet {
    visibility: hidden;
  }
  .brand {
    margin-bottom: 6px;
  }
  .name,
  .logo {
    max-width: min(60%, 320px);
    margin: 0 auto;
  }
  .name {
    /* Words need more room than a logo. The padding is for the "…", which Chrome leaves out when it centres a line. */
    max-width: min(80%, 336px);
    padding: 0 8px;
    font-size: 28px;
    font-weight: 700;
    line-height: 34px;
    text-wrap: balance;
  }
  /* A name can be a whole sentence, and must not run under the player's buttons. */
  .name,
  .episode {
    display: -webkit-box;
    -webkit-line-clamp: 3;
    line-clamp: 3;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
  }
  .episode {
    -webkit-line-clamp: 2;
    line-clamp: 2;
  }
  .logo {
    display: block;
    max-height: 100px;
  }
  /* Out of sight and out of the way until it has loaded. */
  .logo.waiting {
    position: absolute;
    visibility: hidden;
  }
  .episode,
  .status {
    font-size: var(--fs-body);
    color: rgb(255 255 255 / 0.85);
  }
  .status {
    display: flex;
    flex-direction: column;
    align-items: center;
    gap: 14px;
  }
  .spinner {
    display: none;
    width: 44px;
    height: 44px;
    border-width: 3px;
  }
  @media (prefers-reduced-motion: no-preference) {
    .brand {
      animation: breathe 2s ease-in-out infinite alternate;
    }
  }
  @keyframes breathe {
    to {
      transform: scale(1.04);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .spinner {
      display: block;
    }
  }
</style>
