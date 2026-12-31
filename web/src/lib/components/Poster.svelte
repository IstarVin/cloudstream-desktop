<script lang="ts">
  import { titleHref } from "../api";
  import { qualityBadge } from "../quality-label";
  import { useSavedList } from "../saved";
  import { Bookmark, Check } from "@lucide/svelte";
  import type { Snippet } from "svelte";
  import { MediaQuery } from "svelte/reactivity";

  let {
    provider,
    url,
    name,
    poster,
    lead = "",
    meta = "",
    note = "",
    horizontal = false,
    row = false,
    progress = null,
    showProvider = false,
    badge = true,
    quality,
    onplay,
  }: {
    provider: string;
    url: string;
    name: string;
    /** Several are tried in turn, where the best one may not load. */
    poster: string | string[] | null;
    /** Starts the line of `meta`, in the text's own colour. */
    lead?: string;
    meta?: string;
    /** A second line under `meta`. */
    note?: string;
    horizontal?: boolean;
    /** On phones, a compact row with the artwork beside the text. */
    row?: boolean;
    progress?: number | null;
    showProvider?: boolean;
    /** Marks a title that is in the library. */
    badge?: boolean;
    /** The release's quality as the source names it, marked on the artwork. */
    quality?: string;
    /**
     * Gives the card two targets: one plays and the other opens the title. The artwork plays where the text is under it;
     * in the compact row of a phone the text does.
     */
    onplay?: () => void;
  } = $props();

  let failed = $state<string[]>([]);
  const picture = $derived([poster ?? []].flat().find((p) => p && !failed.includes(p)));
  const details = $derived([showProvider ? provider : "", meta].filter(Boolean).join(" · "));
  const savedList = useSavedList(
    () => ({ provider, url }),
    () => badge,
  );
  const saved = $derived(savedList());
  const mark = $derived(quality ? qualityBadge(quality) : null);
  // The width under which `.tile.row` in app.css lays the card out as a row.
  const narrow = new MediaQuery("max-width: 599px");
  const textPlays = $derived(row && narrow.current);
</script>

{#snippet art()}
  <div class="tile-art">
    {#if picture}
      <img
        src={picture}
        alt=""
        loading="lazy"
        referrerpolicy="no-referrer"
        onerror={() => failed.push(picture)}
      />
    {:else}
      <!-- Hidden from screen readers, which get the name from under the artwork. -->
      <span class="untitled" aria-hidden="true"><span>{name}</span></span>
    {/if}
    {#if mark}
      <span class={["quality", mark.tier]}>{mark.label}</span>
    {/if}
    {#if saved}
      <span
        class="badge"
        role="img"
        aria-label={saved === "completed" ? "Completed" : "In your library"}
      >
        {#if saved === "completed"}
          <Check size={12} strokeWidth={3} aria-hidden="true" />
        {:else}
          <Bookmark size={12} fill="currentColor" aria-hidden="true" />
        {/if}
      </span>
    {/if}
    {#if progress != null}
      <div class="progress"><div style="width: {Math.min(100, progress * 100)}%"></div></div>
    {/if}
  </div>
{/snippet}

{#snippet text()}
  <div class="tile-text">
    <div class="tile-name">{name}</div>
    <!-- An empty line keeps cards level, but would part a title from its note. -->
    {#if lead || details || !note}
      <div class="tile-meta">
        {#if lead}<b>{lead}</b>{/if}
        {lead && details ? "·" : ""}
        {details}
      </div>
    {/if}
    {#if note}<div class="tile-meta note">{note}</div>{/if}
  </div>
{/snippet}

{#snippet opens(part: string, content: Snippet)}
  <a class={part} href={titleHref(provider, url)} title={name} aria-label="Open {name}">
    {@render content()}
  </a>
{/snippet}

{#snippet plays(part: string, content: Snippet)}
  <button
    class={part}
    type="button"
    aria-label={[`Play ${name}`, lead, details, note].filter(Boolean).join(", ")}
    onclick={onplay}
  >
    {@render content()}
  </button>
{/snippet}

<div class="tile" class:horizontal class:row class:split={onplay}>
  {#if onplay}
    {@render (textPlays ? opens : plays)("tile-link", art)}
    {@render (textPlays ? plays : opens)("tile-words", text)}
  {:else}
    <a class="tile-link" href={titleHref(provider, url)} title={name}>
      {@render art()}
      {@render text()}
    </a>
  {/if}
</div>

<style>
  img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .untitled {
    position: absolute;
    inset: 0;
    display: grid;
    place-content: center;
    padding: 14px;
    color: var(--muted);
    font-size: var(--fs-body-sm);
    font-weight: 600;
    line-height: 18px;
    text-align: center;
  }
  .untitled span {
    display: -webkit-box;
    -webkit-line-clamp: 3;
    line-clamp: 3;
    -webkit-box-orient: vertical;
    overflow: hidden;
    overflow-wrap: anywhere;
    hyphens: auto;
  }
  .quality {
    position: absolute;
    top: 6px;
    left: 6px;
    padding: 0 6px;
    border-radius: var(--radius-xs);
    background: rgb(0 0 0 / 0.72);
    color: var(--on-image);
    font-size: var(--fs-xs);
    font-weight: 700;
    line-height: 20px;
  }
  .quality.top {
    background: var(--on-image);
    color: var(--accent-ink);
  }
  .quality.poor {
    background: var(--warning);
    color: var(--accent-ink);
  }
  .badge {
    position: absolute;
    top: 6px;
    right: 6px;
    display: grid;
    place-items: center;
    width: 20px;
    height: 20px;
    border-radius: 50%;
    background: var(--on-image);
    color: var(--accent-ink);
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
  /* The compact row's artwork is too low for that much room around the title. */
  @media (max-width: 599px) {
    .row .untitled {
      padding: 8px;
    }
  }
</style>
