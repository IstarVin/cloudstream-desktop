<script lang="ts" module>
  export type Panel = "quality" | "tracks" | "sync" | "speed" | "episodes";
</script>

<script lang="ts">
  import { Check, X } from "@lucide/svelte";
  import { episodeLabel } from "../../api";
  import { orderSubtitles } from "../../player/rules";
  import { webPlayer } from "../../web-player.svelte";
  import SubtitleSync from "./SubtitleSync.svelte";

  let {
    panel,
    onopen,
    onclose,
  }: { panel: Panel; onopen: (panel: Panel) => void; onclose: () => void } = $props();

  const SPEEDS = [0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2, 2.5, 3];
  const title = $derived(
    {
      quality: "Video quality",
      tracks: "Audio & subtitles",
      sync: "Sync subtitles",
      speed: "Speed",
      episodes: "Episodes",
    }[panel],
  );
  const p = webPlayer;
  const subtitles = $derived(orderSubtitles(p.list?.subtitles ?? [], p.current, true));
  const noSubs = $derived(p.subtitlesOff || (!p.subtitle && p.embeddedSub < 0));
  const loaded = $derived(new Set(p.loadedSubs.map((s) => s.id)));
  let current = $state<HTMLElement | null>(null);
  $effect(() => current?.scrollIntoView({ block: "center" }));

  /** Takes focus when the panel opens and hands it back to its button when it closes. */
  function holdFocus(node: HTMLElement) {
    const opener = document.activeElement;
    // The list, so that the arrow and Page keys scroll it straight away.
    node.querySelector<HTMLElement>(".body")?.focus({ preventScroll: true });
    return () =>
      queueMicrotask(() => {
        if (opener instanceof HTMLElement && document.activeElement === document.body)
          opener.focus({ preventScroll: true });
      });
  }
</script>

<div class="panel floating" role="dialog" aria-label={title} tabindex="-1" {@attach holdFocus}>
  <div class="grab"></div>
  <header>
    <h2>{title}</h2>
    <button class="close" onclick={onclose} aria-label="Close"
      ><X size={20} strokeWidth={1.8} aria-hidden="true" /></button
    >
  </header>
  {#if panel === "sync"}
    <SubtitleSync />
  {:else}
    <div class="body" tabindex="-1">
      {#if panel === "quality"}
        <button
          class={["row", { on: p.level < 0 }]}
          aria-pressed={p.level < 0}
          onclick={() => p.setLevel(-1)}
        >
          <span>Auto</span>{#if p.level < 0}<Check size={20} aria-hidden="true" />{/if}
        </button>
        {#each p.levels as l (l.id)}
          <button
            class={["row", { on: p.level === l.id }]}
            aria-pressed={p.level === l.id}
            onclick={() => p.setLevel(l.id)}
          >
            <span>{l.label}</span>{#if p.level === l.id}<Check size={20} aria-hidden="true" />{/if}
          </button>
        {/each}
      {:else if panel === "tracks"}
        {#if p.audioTracks.length > 1}
          <h3>Audio</h3>
          {#each p.audioTracks as a (a.id)}
            <button class={["row", { on: a.selected }]} onclick={() => p.setAudio(a.id)}>
              <span>{a.label}</span>{#if a.selected}<Check size={20} aria-hidden="true" />{/if}
            </button>
          {/each}
        {/if}
        <div class="heading">
          <h3>Subtitles</h3>
          {#if p.canSync}
            <button class="sync" onclick={() => onopen("sync")} aria-label="Sync subtitles"
              >Sync</button
            >
          {/if}
        </div>
        {#if p.subtitleError}<p class="failed" role="alert">{p.subtitleError}</p>{/if}
        <button class={["row", { on: noSubs }]} onclick={() => p.subtitlesOffNow()}>
          <span>Off</span>{#if noSubs}<Check size={20} aria-hidden="true" />{/if}
        </button>
        {#each p.embeddedSubs as e (e.id)}
          <button
            class={["row", { on: p.embeddedSub === e.id }]}
            onclick={() => p.selectEmbedded(e.id)}
          >
            <span>{e.label} <small>in stream</small></span>{#if p.embeddedSub === e.id}<Check
                size={20}
                aria-hidden="true"
              />{/if}
          </button>
        {/each}
        {#each subtitles as s (s.id)}
          <button class={["row", { on: p.subtitle === s.id }]} onclick={() => p.selectSubtitle(s)}>
            <span
              >{s.lang}
              {#if s.format === "ttml"}<small>not supported here</small
                >{:else if !loaded.has(s.id)}<small>loads on select</small>{/if}</span
            >{#if p.subtitle === s.id}<Check size={20} aria-hidden="true" />{/if}
          </button>
        {/each}
        {#if !subtitles.length && !p.embeddedSubs.length}
          <p class="muted">
            {p.list?.done ? "No subtitles for this episode." : "Looking for subtitles…"}
          </p>
        {/if}
      {:else if panel === "speed"}
        {#each SPEEDS as s (s)}
          <button class={["row", { on: p.rate === s }]} onclick={() => p.setRate(s)}>
            <span>{s === 1 ? "Normal" : `${s}×`}</span>{#if p.rate === s}<Check
                size={20}
                aria-hidden="true"
              />{/if}
          </button>
        {/each}
      {:else if p.item}
        {#each p.item.episodes as e, i (e.data)}
          {@const now = i === p.item.index}
          {@const prog = e.progress}
          <button
            class={["row", "ep", { on: now }]}
            onclick={() => {
              p.episodeAt(i);
              onclose();
            }}
            {@attach (el) => {
              if (now) current = el;
            }}
          >
            <span class="ep-text">
              <span>{episodeLabel(e, i)}</span>
              {#if prog?.watched}<small>Watched</small>{:else if prog && prog.duration > 0}<span
                  class="bar"
                  ><span style:width="{(prog.position / prog.duration) * 100}%"></span></span
                >{/if}
            </span>
            {#if now}
              <small class="playing">Playing</small>
              <Check size={20} aria-hidden="true" />
            {/if}
          </button>
        {/each}
      {/if}
    </div>
  {/if}
</div>

<style>
  /* A sheet floating over the dimmed picture. The dim is a shadow, so a click on it still reaches the player. */
  .panel {
    position: absolute;
    left: calc(10px + env(safe-area-inset-left, 0px));
    right: calc(10px + env(safe-area-inset-right, 0px));
    bottom: calc(10px + var(--safe-b));
    width: min(560px, calc(100% - 20px));
    max-height: 86%;
    margin: 0 auto;
    display: flex;
    flex-direction: column;
    border-radius: var(--radius-dialog);
    box-shadow: 0 0 0 100vmax var(--scrim);
    z-index: 5;
    animation: up 200ms cubic-bezier(0.16, 1, 0.3, 1) both;
  }
  .panel:focus,
  .body:focus {
    outline: none;
  }
  /* No further than the gap: past the edge, scrolling to the current row would move the whole player. */
  @keyframes up {
    from {
      opacity: 0;
      transform: translateY(10px);
    }
  }
  .grab {
    flex: none;
    width: 36px;
    height: 4px;
    border-radius: 2px;
    background: rgb(255 255 255 / 0.25);
    margin: 8px auto 0;
  }
  /* The heading, the group labels and the rows' text all start 20px in. */
  header {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 4px 12px 4px 20px;
  }
  h2 {
    flex: 1;
    font-size: var(--fs-title);
    margin: 0;
  }
  h3 {
    font-size: var(--fs-body-sm);
    font-weight: 600;
    color: var(--muted);
    margin: 16px 12px 6px;
  }
  h3:first-child {
    margin-top: 4px;
  }
  .heading {
    display: flex;
    align-items: center;
    justify-content: space-between;
    min-height: 44px;
    margin-top: 8px;
  }
  .heading h3 {
    margin: 0 12px;
  }
  .sync {
    min-height: 44px;
    padding: 0 16px;
    border-radius: var(--radius);
    font-weight: 600;
  }
  .sync:hover {
    background: var(--surface-2);
  }
  .close {
    width: 44px;
    height: 44px;
    flex-shrink: 0;
    display: grid;
    place-items: center;
    border-radius: 50%;
  }
  .close:hover {
    background: var(--surface-2);
  }
  .body {
    overflow-y: auto;
    padding: 4px 8px 8px;
    flex: 1 1 auto;
  }
  .row {
    width: 100%;
    min-height: 48px;
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 8px 12px;
    border-radius: var(--radius);
    text-align: left;
    transition: background-color 150ms ease;
  }
  .row > :first-child {
    flex: 1;
    min-width: 0;
  }
  /* Two lines: what is watched under the name. */
  .row.ep {
    min-height: 56px;
  }
  .row:hover {
    background: var(--surface-2);
  }
  .row.on {
    background: var(--selected);
  }
  .row :global(svg) {
    color: var(--accent);
  }
  small {
    color: var(--muted);
    font-size: var(--fs-sm);
    margin-left: 4px;
  }
  .ep-text {
    display: flex;
    flex-direction: column;
    gap: 5px;
  }
  .ep-text small {
    margin: 0;
  }
  .playing {
    color: var(--accent);
    flex-shrink: 0;
  }
  .bar {
    display: block;
    width: 120px;
    height: 3px;
    border-radius: 2px;
    background: var(--surface-3);
    overflow: hidden;
  }
  .bar span {
    display: block;
    height: 100%;
    background: var(--accent);
  }
  .muted,
  .failed {
    padding: 4px 12px;
  }
  .failed {
    color: var(--danger);
  }
  /* In a wide window, and in one too low for a sheet, a panel down the side. Panels only open while the player fills it. */
  @media (min-width: 900px), (min-width: 600px) and (max-height: 479px) {
    .panel {
      top: calc(10px + env(safe-area-inset-top, 0px));
      left: auto;
      width: 360px;
      max-height: none;
      margin: 0;
      animation-name: side-in;
    }
    .grab {
      display: none;
    }
    header {
      padding-top: 12px;
    }
  }
  @keyframes side-in {
    from {
      opacity: 0;
      transform: translateX(10px);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .panel {
      animation: none;
    }
  }
</style>
