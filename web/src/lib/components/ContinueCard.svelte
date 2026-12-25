<script lang="ts">
  import { splitEpisodeLabel, titleHref } from "../api";
  import { shortTimeLeft, wideImages } from "../history-format";
  import type { ContinueEntry } from "../types";
  import { Play } from "@lucide/svelte";

  let {
    entry,
    onplay,
  }: {
    entry: ContinueEntry;
    /** The play button on the artwork; the rest of the card opens the title. */
    onplay: () => void;
  } = $props();

  let failed = $state<string[]>([]);
  const picture = $derived(wideImages(entry).find((p) => !failed.includes(p)));
  const episode = $derived(splitEpisodeLabel(entry.episodeLabel));
  const left = $derived(shortTimeLeft(entry.position, entry.duration));
  const progress = $derived(entry.duration ? entry.position / entry.duration : null);
</script>

<div class="tile horizontal continue">
  <!-- Labelled as a whole: the title comes first, and the source isn't written on the card. -->
  <a
    class="tile-link"
    href={titleHref(entry.provider, entry.url)}
    title={entry.title}
    aria-label={[entry.title, entry.episodeLabel, left, entry.provider].filter(Boolean).join(", ")}
  >
    <div class="tile-art" class:pictured={picture}>
      {#if picture}
        <img
          src={picture}
          alt=""
          loading="lazy"
          referrerpolicy="no-referrer"
          onerror={() => failed.push(picture)}
        />
      {/if}
      {#if left}<span class="left">{left}</span>{/if}
      <div class="words">
        {#if episode.number}<div class="number">{episode.number}</div>{/if}
        <div class="show">{entry.title}</div>
        {#if episode.name}<div class="episode">{episode.name}</div>{/if}
      </div>
      {#if progress != null}
        <div class="progress"><div style="width: {Math.min(100, progress * 100)}%"></div></div>
      {/if}
    </div>
  </a>
  <button
    class="play"
    type="button"
    aria-label={`Resume ${entry.title}${entry.episodeLabel ? `, ${entry.episodeLabel}` : ""}`}
    onclick={onplay}
    ><Play size={20} fill="currentColor" strokeWidth={1.8} aria-hidden="true" /></button
  >
</div>

<style>
  .continue {
    /* The button is placed against the card's height, which must stay the artwork's. */
    align-self: flex-start;
  }
  /*
   * A column that may outgrow 16:9, so that large text is never clipped or run into the time left: clipping, unlike
   * hiding, leaves the box as tall as what is in it.
   */
  .tile-art {
    display: flex;
    flex-direction: column;
    overflow: clip;
  }
  img {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
    /*
     * Melts into the page's colour under the words: in small steps, or its start shows as a line across a bright picture.
     * A mask rather than a layer over it, which would let the picture shine through at the rounded corners.
     */
    mask-image: linear-gradient(
      #000 28%,
      rgb(0 0 0 / 0.88) 38%,
      rgb(0 0 0 / 0.62) 49%,
      rgb(0 0 0 / 0.32) 61%,
      rgb(0 0 0 / 0.12) 78%,
      rgb(0 0 0 / 0.05)
    );
  }
  .tile-art.pictured {
    background: var(--bg);
  }
  .left {
    position: relative;
    align-self: flex-end;
    margin: 7px 7px 0 0;
    padding: 3px 7px;
    border-radius: var(--radius-xs);
    background: color-mix(in srgb, var(--bg) 80%, transparent);
    font-size: var(--fs-xs);
    font-weight: 600;
    line-height: 14px;
  }
  .words {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: 2px;
    margin-top: auto;
    padding: 4px 10px 11px;
  }
  .number {
    font-size: var(--fs-xs);
    font-weight: 600;
    line-height: 14px;
  }
  .show,
  .episode {
    white-space: nowrap;
    overflow: hidden;
    text-overflow: ellipsis;
  }
  .show {
    font-size: var(--fs-body);
    font-weight: 600;
    line-height: 18px;
  }
  .episode {
    color: color-mix(in srgb, var(--text) 72%, transparent);
    font-size: var(--fs-xs);
    font-weight: 500;
    line-height: 14px;
  }
  .progress {
    position: absolute;
    left: 9px;
    right: 9px;
    bottom: 4px;
    height: 3px;
    overflow: hidden;
    border-radius: var(--radius-full);
    background: rgb(255 255 255 / 0.25);
  }
  .progress div {
    height: 100%;
    border-radius: inherit;
    background: var(--accent);
  }
  /* Beside the link rather than inside it. Centred, but moved up so that three lines of text stay clear below it. */
  .play {
    position: absolute;
    left: calc(50% - 22px);
    top: max(0px, min(50% - 22px, 100% - 109px));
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
  }
  .play:hover {
    border-color: var(--accent);
    background: var(--accent);
    color: var(--accent-ink);
  }
</style>
