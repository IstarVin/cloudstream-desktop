<script lang="ts">
  import { titleHref } from "../api";
  import { Play } from "@lucide/svelte";

  let {
    provider,
    url,
    name,
    poster,
    meta = "",
    note = "",
    horizontal = false,
    row = false,
    progress = null,
    href = null,
    showProvider = false,
    onplay,
  }: {
    provider: string;
    url: string;
    name: string;
    poster: string | null;
    meta?: string;
    /** A second line under `meta`. */
    note?: string;
    horizontal?: boolean;
    /** On phones, a compact row with the artwork beside the text. */
    row?: boolean;
    progress?: number | null;
    href?: string | null;
    showProvider?: boolean;
    /** Adds a play button on the artwork; the rest of the card still opens the title. */
    onplay?: () => void;
  } = $props();

  let failed = $state<string | null>(null);
  const initials = $derived(
    name
      .split(/\s+/)
      .slice(0, 2)
      .map((w) => w[0])
      .join("")
      .toUpperCase(),
  );
</script>

<div class="card" class:horizontal class:row>
  <a class="link" href={href ?? titleHref(provider, url)} title={name}>
    <div class="art">
      <!-- Stays underneath, so a slow, stalled or broken image never leaves an empty card. -->
      <span class="initials" aria-hidden="true">{initials}</span>
      {#if poster && poster !== failed}
        <img
          src={poster}
          alt=""
          loading="lazy"
          referrerpolicy="no-referrer"
          onerror={() => (failed = poster)}
        />
      {/if}
      {#if progress != null}
        <div class="progress"><div style="width: {Math.min(100, progress * 100)}%"></div></div>
      {/if}
    </div>
    <div class="text">
      <div class="name">{name}</div>
      {#if meta || showProvider}
        <div class="meta">{[showProvider ? provider : "", meta].filter(Boolean).join(" · ")}</div>
      {/if}
      {#if note}<div class="meta">{note}</div>{/if}
    </div>
  </a>
  {#if onplay}
    <div class="play-area">
      <button
        class="play"
        type="button"
        aria-label={`Resume ${name}${meta ? `, ${meta}` : ""}`}
        onclick={onplay}
        ><Play size={20} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></button
      >
    </div>
  {/if}
</div>

<style>
  .card {
    position: relative;
    width: var(--card-w, 132px);
    flex-shrink: 0;
    scroll-snap-align: start;
  }
  .card.horizontal {
    width: var(--card-w-h, 220px);
  }
  .art {
    position: relative;
    aspect-ratio: 2 / 3;
    border-radius: var(--radius);
    overflow: hidden;
    background: var(--surface-2);
    border: 1px solid var(--line);
    display: grid;
    place-items: center;
    transition: transform 0.25s;
  }
  .horizontal .art {
    aspect-ratio: 16 / 9;
  }
  img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .link {
    display: block;
    border-radius: var(--radius);
  }
  .card:hover .art,
  .link:focus-visible .art {
    transform: scale(1.04);
    border-color: var(--muted);
  }
  @media (prefers-reduced-motion: reduce) {
    .art {
      transition: none;
    }
    .card:hover .art,
    .link:focus-visible .art {
      transform: none;
    }
  }
  .card:hover .name,
  .link:focus-visible .name {
    color: var(--accent);
  }
  /* Lies over the artwork, so the button is beside the link rather than inside it. */
  .play-area {
    position: absolute;
    inset: 0 0 auto;
    aspect-ratio: 2 / 3;
    display: grid;
    place-items: center;
    pointer-events: none;
  }
  .horizontal .play-area {
    aspect-ratio: 16 / 9;
  }
  .play {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    padding-left: 2px;
    border: 2px solid var(--on-image);
    border-radius: 50%;
    background: var(--overlay);
    color: var(--on-image);
    box-shadow: 0 2px 12px rgb(0 0 0 / 0.5);
    pointer-events: auto;
  }
  .play:hover {
    border-color: var(--accent);
    background: var(--accent);
    color: var(--accent-ink);
  }
  .initials {
    font-size: var(--fs-headline);
    font-weight: 700;
    color: var(--faint);
  }
  .progress {
    position: absolute;
    left: 0;
    right: 0;
    bottom: 0;
    height: 4px;
    background: rgb(0 0 0 / 0.5);
  }
  .progress div {
    height: 100%;
    background: var(--accent);
  }
  .name {
    margin-top: 8px;
    font-size: var(--fs-body);
    font-weight: 600;
    display: -webkit-box;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
    overflow: hidden;
  }
  .meta {
    font-size: var(--fs-body-sm);
    color: var(--muted);
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  @media (max-width: 599px) {
    .card.row {
      width: 100%;
    }
    .row .link {
      display: flex;
      align-items: center;
      gap: 12px;
    }
    .row .art {
      flex: 0 0 128px;
    }
    .row:hover .art,
    .row .link:focus-visible .art {
      transform: none;
    }
    .row .text {
      flex: 1;
      min-width: 0;
    }
    .row .name {
      margin-top: 0;
    }
    .row .meta {
      white-space: normal;
    }
  }
  @media (max-width: 359px) {
    .row .art {
      flex-basis: 104px;
    }
  }
  @media (min-width: 900px) {
    .card {
      width: var(--card-w, 164px);
    }
    .card.horizontal {
      width: var(--card-w-h, 272px);
    }
  }
</style>
