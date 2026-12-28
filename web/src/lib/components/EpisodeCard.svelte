<script lang="ts">
  import { Check, CircleCheck } from "@lucide/svelte";
  import { formatTime } from "../api";
  import type { Episode } from "../types";
  import DownloadButton from "./DownloadButton.svelte";

  /** An episode of a short season: its picture with the words on it. The card plays; its buttons sit beside that one. */
  let {
    episode: e,
    index,
    next,
    playing,
    background,
    downloadFrom,
    onplay,
    onwatched,
  }: {
    episode: Episode;
    /** Its place among the title's episodes, which numbers one without a number. */
    index: number;
    next: boolean;
    playing: boolean;
    /** The title's, for an episode without a picture of its own. */
    background: string | null;
    downloadFrom?: { provider: string; url: string; title: string };
    onplay: () => void;
    onwatched: () => void;
  } = $props();

  let failed = $state<string[]>([]);
  const picture = $derived([e.poster, background].find((p) => p && !failed.includes(p)));
  const number = $derived(e.episode ?? index + 1);
  const name = $derived(e.name ?? `Episode ${number}`);
  const p = $derived(e.progress);
  const started = $derived(!!p && !p.watched && p.duration > 0 && p.position > 0);
  // The one line cuts off what is last, so the date goes there.
  const meta = $derived(
    [
      p?.watched ? "Watched" : "",
      p && !p.watched && p.position > 30
        ? p.duration > p.position
          ? `${formatTime(p.duration - p.position)} left`
          : `${formatTime(p.position)} watched`
        : "",
      e.runtime ? `${e.runtime} min` : "",
      e.date ? new Date(e.date).toLocaleDateString() : "",
    ]
      .filter(Boolean)
      .join(" · "),
  );
  const status = $derived(playing ? "Playing" : next ? "Up next" : "");
</script>

<li class={["episode-card", { watched: p?.watched }]}>
  <button
    class="play"
    onclick={onplay}
    aria-label="Play episode {number}{e.name ? `: ${e.name}` : ''}"
    aria-current={playing ? "true" : undefined}
    data-next-episode={next ? "" : undefined}
  >
    {#if picture}
      {#key picture}
        <img
          src={picture}
          alt=""
          loading="lazy"
          referrerpolicy="no-referrer"
          onerror={() => failed.push(picture)}
        />
      {/key}
    {/if}
    <span class="scrim"></span>
    <span class="words">
      <span class="badges">
        <span class="code">{e.season != null ? `S${e.season} ` : ""}E{number}</span>
        {#if p?.watched}<Check size={16} strokeWidth={2.4} aria-hidden="true" />{/if}
      </span>
      <span class="name">{name}</span>
      {#if e.description}<span class="plot">{e.description}</span>{/if}
      {#if status || meta}
        <span class="meta"
          >{#if status}<b>{status}</b>{meta ? " · " : ""}{/if}{meta}</span
        >
      {/if}
    </span>
    {#if started}
      <span class="progress"
        ><span style:width={`${Math.min(100, (p!.position / p!.duration) * 100)}%`}></span></span
      >
    {/if}
  </button>
  <div class="tools">
    {#if downloadFrom}
      <DownloadButton
        provider={downloadFrom.provider}
        url={downloadFrom.url}
        title={downloadFrom.title}
        data={e.data}
        label={name}
      />
    {/if}
    <button
      class="mark"
      onclick={onwatched}
      aria-label="{p?.watched ? 'Mark unwatched' : 'Mark watched'}: {name}"
      title={p?.watched ? "Mark unwatched" : "Mark watched"}
      aria-pressed={!!p?.watched}
    >
      {#if p?.watched}<CircleCheck size={19} strokeWidth={1.8} aria-hidden="true" />{:else}<Check
          size={19}
          strokeWidth={1.8}
          aria-hidden="true"
        />{/if}
    </button>
  </div>
</li>

<style>
  li {
    position: relative;
    display: flex;
    overflow: hidden;
    background: var(--surface-2);
    color: var(--on-image);
  }
  /* The line around the card, over the picture. */
  li::after {
    content: "";
    position: absolute;
    inset: 0;
    border: 1px solid rgb(255 255 255 / 0.12);
    border-radius: inherit;
    pointer-events: none;
  }
  li:has(.play:focus-visible) {
    outline: 2px solid var(--accent);
    outline-offset: 2px;
  }
  .play {
    display: flex;
    flex: 1;
    flex-direction: column;
    justify-content: flex-end;
    min-width: 0;
    /* Room for the buttons above the words. */
    padding: 52px 12px 12px;
    color: inherit;
    text-align: left;
  }
  .play:focus-visible {
    outline: none;
  }
  img,
  .scrim {
    position: absolute;
    inset: 0;
    width: 100%;
    height: 100%;
    object-fit: cover;
  }
  .watched img {
    opacity: 0.55;
  }
  .scrim {
    background: linear-gradient(
      transparent,
      rgb(0 0 0 / 0.35) 30%,
      rgb(0 0 0 / 0.75) 60%,
      rgb(0 0 0 / 0.9)
    );
  }
  .words {
    position: relative;
    display: flex;
    flex-direction: column;
    gap: 4px;
    min-width: 0;
  }
  .badges {
    display: flex;
    align-items: center;
    gap: 6px;
  }
  .code {
    padding: 3px 7px;
    border-radius: 6px;
    background: rgb(0 0 0 / 0.6);
    font-size: var(--fs-xs);
    font-weight: 600;
    line-height: 16px;
  }
  .name,
  .meta {
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  .name {
    font-size: var(--fs-body-app);
    font-weight: 700;
    line-height: 20px;
  }
  .plot {
    display: -webkit-box;
    overflow: hidden;
    color: rgb(255 255 255 / 0.78);
    font-size: var(--fs-sm);
    line-height: 17px;
    overflow-wrap: anywhere;
    -webkit-line-clamp: 2;
    line-clamp: 2;
    -webkit-box-orient: vertical;
  }
  .meta {
    color: rgb(255 255 255 / 0.7);
    font-size: var(--fs-sm);
    line-height: 16px;
  }
  .meta b {
    color: var(--on-image);
    font-weight: 600;
  }
  /* In the padding under the words. */
  .progress {
    position: absolute;
    right: 12px;
    bottom: 4px;
    left: 12px;
    height: 4px;
    overflow: hidden;
    border-radius: var(--radius-full);
    background: rgb(255 255 255 / 0.25);
  }
  .progress span {
    display: block;
    height: 100%;
    background: var(--on-image);
  }
  /* 44 targets around 36 circles, which stand 8 from the edges. */
  .tools {
    position: absolute;
    top: 4px;
    right: 4px;
    display: flex;
  }
  .mark,
  .tools :global(.download) {
    display: grid;
    place-items: center;
    width: 44px;
    height: 44px;
    border: 4px solid transparent;
    border-radius: 50%;
    background: rgb(0 0 0 / 0.5) padding-box;
    color: var(--on-image);
  }
  .mark:hover,
  .tools :global(.download:hover:not(:disabled)) {
    background: rgb(0 0 0 / 0.75) padding-box;
    color: var(--on-image);
  }
  .tools :global(.download.failed) {
    color: var(--danger);
  }
  .mark:focus-visible,
  .tools :global(.download:focus-visible) {
    outline-offset: -4px;
  }
</style>
